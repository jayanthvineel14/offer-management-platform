package worker

import (
	"context"
	"crypto/sha256"
	"encoding/csv"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"

	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/marketingcloud"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/metrics"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/outbox"
)

// EventTypeAudienceDelivery asks for one decided audience to be loaded into
// Marketing Cloud and its journey started.
const EventTypeAudienceDelivery = "audience.delivery"

var sha256Hex = regexp.MustCompile(`^[0-9a-f]{64}$`)

type audiencePayload struct {
	RunID        string   `json:"runId"`
	OfferID      string   `json:"offerId"`
	OfferVersion int      `json:"offerVersion"`
	Channel      string   `json:"channel"`
	SendDate     string   `json:"sendDate"`
	File         string   `json:"file"`
	FileSHA256   string   `json:"fileSha256"`
	Rows         int64    `json:"rows"`
	SeedKeys     []string `json:"seedKeys"`
	ExpectedRows int64    `json:"expectedRows"`
}

// AudiencePublisher delivers decided audiences to Marketing Cloud:
//
//  1. the audience file, written by the decision engine to a shared volume,
//     must have the SHA-256 recorded in the decision;
//  2. its rows and the seed contacts are upserted into a data extension in
//     batches keyed by run, offer, channel and customer, so a retried batch
//     overwrites rather than duplicates;
//  3. the rows Marketing Cloud holds for the audience are counted and must
//     equal the rows decided plus the seeds; on a mismatch delivery stops
//     with a permanent error before any customer enters the journey;
//  4. one journey entry event starts the journey for the audience.
//
// Batches already confirmed for an event are not sent again when the worker
// retries it, so a failure in batch 40 resumes at batch 40.
type AudiencePublisher struct {
	Client             *marketingcloud.Client
	RunsDir            string
	DataExtensionKey   string
	EventDefinitionKey string
	BatchSize          int
	Metrics            *metrics.Registry

	mu       sync.Mutex
	progress map[string]int64
}

// Publish delivers one audience and reports the rows Marketing Cloud holds.
func (p *AudiencePublisher) Publish(ctx context.Context, ev outbox.Event) (outbox.Ack, error) {
	d, err := decodeAudience(ev)
	if err != nil {
		return outbox.Ack{}, err
	}
	path, err := p.resolve(d.File)
	if err != nil {
		return outbox.Ack{}, err
	}
	if err := verifyFile(path, d.FileSHA256); err != nil {
		return outbox.Ack{}, err
	}
	if err := p.uploadRows(ctx, ev.EventID, path, d); err != nil {
		return outbox.Ack{}, err
	}
	if err := p.Client.UpsertRows(ctx, p.DataExtensionKey, seedRows(d)); err != nil {
		return outbox.Ack{}, err
	}
	held, err := p.Client.CountRows(ctx, p.DataExtensionKey, map[string]string{
		"RunId": d.RunID, "OfferId": d.OfferID, "Channel": d.Channel,
	})
	if err != nil {
		return outbox.Ack{}, err
	}
	if held != d.ExpectedRows {
		p.forget(ev.EventID)
		if p.Metrics != nil {
			p.Metrics.IncReconciliationFailure()
		}
		return outbox.Ack{}, &PermanentError{Reason: fmt.Sprintf(
			"reconciliation failed: Marketing Cloud holds %d rows for this audience, expected %d (%d decided + %d seeds); the journey was not started",
			held, d.ExpectedRows, d.Rows, len(d.SeedKeys))}
	}
	entry := marketingcloud.JourneyEntry{
		ContactKey:         "audience:" + d.RunID + ":" + d.OfferID + ":" + d.Channel,
		EventDefinitionKey: p.EventDefinitionKey,
		Data: map[string]any{
			"RunId":            d.RunID,
			"OfferId":          d.OfferID,
			"OfferVersion":     d.OfferVersion,
			"Channel":          d.Channel,
			"SendDate":         d.SendDate,
			"DataExtensionKey": p.DataExtensionKey,
			"Rows":             held,
		},
	}
	if err := p.Client.EnterJourney(ctx, entry); err != nil {
		return outbox.Ack{}, err
	}
	p.forget(ev.EventID)
	return outbox.Ack{AcceptedRows: &held}, nil
}

// uploadRows streams the audience file in batches, skipping the batches a
// previous attempt for the same event already delivered.
func (p *AudiencePublisher) uploadRows(ctx context.Context, eventID, path string, d audiencePayload) error {
	f, err := os.Open(path)
	if err != nil {
		return &PermanentError{Reason: "open audience file: " + err.Error()}
	}
	defer f.Close()
	r := csv.NewReader(f)
	r.ReuseRecord = true
	header, err := r.Read()
	if err != nil || len(header) == 0 || header[0] != "customer_key" {
		return &PermanentError{Reason: "audience file " + d.File + " does not start with a customer_key header"}
	}
	columns := append([]string(nil), header[1:]...)
	done := p.uploaded(eventID)
	batchSize := max(p.BatchSize, 1)
	batch := make([]marketingcloud.Row, 0, batchSize)
	var read int64
	flush := func() error {
		if len(batch) == 0 {
			return nil
		}
		first := read - int64(len(batch))
		if first >= done {
			if err := p.Client.UpsertRows(ctx, p.DataExtensionKey, batch); err != nil {
				return err
			}
			p.record(eventID, read)
			if p.Metrics != nil {
				p.Metrics.AddAudienceRows(int64(len(batch)))
			}
		}
		batch = batch[:0]
		return nil
	}
	for {
		record, err := r.Read()
		if errors.Is(err, io.EOF) {
			break
		}
		if err != nil {
			return &PermanentError{Reason: "read audience file: " + err.Error()}
		}
		values := map[string]any{"IsSeed": false}
		for i, column := range columns {
			values[column] = record[i+1]
		}
		batch = append(batch, marketingcloud.Row{Keys: audienceKeys(d, record[0]), Values: values})
		read++
		if len(batch) == batchSize {
			if err := flush(); err != nil {
				return err
			}
		}
	}
	if err := flush(); err != nil {
		return err
	}
	if read != d.Rows {
		return &PermanentError{Reason: fmt.Sprintf("audience file has %d rows, the decision recorded %d", read, d.Rows)}
	}
	return nil
}

func audienceKeys(d audiencePayload, customerKey string) map[string]string {
	return map[string]string{"RunId": d.RunID, "OfferId": d.OfferID, "Channel": d.Channel, "CustomerKey": customerKey}
}

// seedRows are internal test contacts added to every audience so the team
// sees exactly what customers receive.
func seedRows(d audiencePayload) []marketingcloud.Row {
	rows := make([]marketingcloud.Row, 0, len(d.SeedKeys))
	for _, key := range d.SeedKeys {
		rows = append(rows, marketingcloud.Row{Keys: audienceKeys(d, key), Values: map[string]any{"IsSeed": true}})
	}
	return rows
}

// resolve maps the event's relative file name onto the runs directory and
// refuses names that would leave it.
func (p *AudiencePublisher) resolve(file string) (string, error) {
	clean := filepath.Clean(filepath.FromSlash(file))
	if filepath.IsAbs(clean) || clean == "." || strings.HasPrefix(clean, ".."+string(filepath.Separator)) || clean == ".." {
		return "", &PermanentError{Reason: fmt.Sprintf("audience file %q is outside the runs directory", file)}
	}
	return filepath.Join(p.RunsDir, clean), nil
}

func verifyFile(path, want string) error {
	f, err := os.Open(path)
	if err != nil {
		return &PermanentError{Reason: "open audience file: " + err.Error()}
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return fmt.Errorf("hash audience file: %w", err)
	}
	if got := hex.EncodeToString(h.Sum(nil)); got != want {
		return &PermanentError{Reason: fmt.Sprintf("audience file %s has SHA-256 %s, the decision recorded %s", filepath.Base(path), got, want)}
	}
	return nil
}

func decodeAudience(ev outbox.Event) (audiencePayload, error) {
	var d audiencePayload
	if err := json.Unmarshal(ev.Payload, &d); err != nil {
		return d, &PermanentError{Reason: "payload is not valid JSON: " + err.Error()}
	}
	var missing []string
	for name, value := range map[string]string{"runId": d.RunID, "offerId": d.OfferID, "channel": d.Channel, "file": d.File} {
		if value == "" {
			missing = append(missing, name)
		}
	}
	if len(missing) > 0 {
		return d, &PermanentError{Reason: "payload is missing " + strings.Join(sortedStrings(missing), ", ")}
	}
	if !sha256Hex.MatchString(d.FileSHA256) {
		return d, &PermanentError{Reason: "payload has no valid fileSha256"}
	}
	if len(d.SeedKeys) == 0 {
		return d, &PermanentError{Reason: "delivery has no seed contacts; every audience must include them"}
	}
	if d.Rows < 0 || d.ExpectedRows != d.Rows+int64(len(d.SeedKeys)) {
		return d, &PermanentError{Reason: "expectedRows " + strconv.FormatInt(d.ExpectedRows, 10) +
			" is not rows plus seeds"}
	}
	return d, nil
}

// AudienceRunID returns the decision run of an audience delivery event, or ""
// for any other event. The worker uses it to stop delivering a run's other
// audiences once one has failed permanently.
func AudienceRunID(ev outbox.Event) string {
	if ev.EventType != EventTypeAudienceDelivery {
		return ""
	}
	var d struct {
		RunID string `json:"runId"`
	}
	if json.Unmarshal(ev.Payload, &d) != nil {
		return ""
	}
	return d.RunID
}

func (p *AudiencePublisher) uploaded(eventID string) int64 {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.progress[eventID]
}

func (p *AudiencePublisher) record(eventID string, rows int64) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.progress == nil {
		p.progress = make(map[string]int64)
	}
	p.progress[eventID] = rows
}

func (p *AudiencePublisher) forget(eventID string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	delete(p.progress, eventID)
}
