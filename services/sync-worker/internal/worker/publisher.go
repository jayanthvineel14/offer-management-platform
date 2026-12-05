package worker

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"sort"
	"strconv"
	"strings"

	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/marketingcloud"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/outbox"
)

// EventTypeOfferPublished announces an approved offer version to deliver to Marketing Cloud.
const EventTypeOfferPublished = "offer.published"

// PermanentError marks a failure that retrying cannot fix, such as a payload
// the worker cannot map. The event is reported as permanently failed.
type PermanentError struct {
	Reason string
}

func (e *PermanentError) Error() string { return e.Reason }

// MarketingCloudPublisher maps an offer.published event onto Marketing Cloud:
// first the offer row is upserted into a data extension (keyed by offer id
// and version, so repeating it is harmless), then the journey entry event is
// fired.
type MarketingCloudPublisher struct {
	Client             *marketingcloud.Client
	DataExtensionKey   string
	EventDefinitionKey string
}

type offerPayload struct {
	OfferID     string `json:"offerId"`
	Version     int    `json:"version"`
	ContentHash string `json:"contentHash"`
	PublishedAt string `json:"publishedAt"`
	Offer       struct {
		Name        string          `json:"name"`
		ProductCode string          `json:"productCode"`
		StartDate   string          `json:"startDate"`
		EndDate     string          `json:"endDate"`
		BudgetCap   json.Number     `json:"budgetCap"`
		Terms       json.RawMessage `json:"terms"`
		Disclaimer  string          `json:"disclaimer"`
		Messages    json.RawMessage `json:"messages"`
		Eligibility json.RawMessage `json:"eligibility"`
	} `json:"offer"`
	Audience struct {
		SegmentCode         string      `json:"segmentCode"`
		Channels            []string    `json:"channels"`
		ControlGroupPercent int         `json:"controlGroupPercent"`
		Priority            int         `json:"priority"`
		ValueScore          json.Number `json:"valueScore"`
		AudienceCap         int64       `json:"audienceCap"`
	} `json:"audience"`
}

// Publish delivers one event.
func (p *MarketingCloudPublisher) Publish(ctx context.Context, ev outbox.Event) (outbox.Ack, error) {
	payload, err := decodePayload(ev)
	if err != nil {
		return outbox.Ack{}, err
	}
	row := marketingcloud.Row{
		Keys: map[string]string{
			"OfferId": payload.OfferID,
			"Version": strconv.Itoa(payload.Version),
		},
		Values: map[string]any{
			"Name":                payload.Offer.Name,
			"ProductCode":         payload.Offer.ProductCode,
			"Terms":               string(payload.Offer.Terms),
			"Disclaimer":          payload.Offer.Disclaimer,
			"Messages":            string(payload.Offer.Messages),
			"StartDate":           payload.Offer.StartDate,
			"EndDate":             payload.Offer.EndDate,
			"BudgetCap":           payload.Offer.BudgetCap.String(),
			"Eligibility":         string(payload.Offer.Eligibility),
			"SegmentCode":         payload.Audience.SegmentCode,
			"Channels":            strings.Join(payload.Audience.Channels, ","),
			"ControlGroupPercent": strconv.Itoa(payload.Audience.ControlGroupPercent),
			"Priority":            strconv.Itoa(payload.Audience.Priority),
			"ValueScore":          payload.Audience.ValueScore.String(),
			"AudienceCap":         strconv.FormatInt(payload.Audience.AudienceCap, 10),
			"ContentHash":         payload.ContentHash,
			"PublishedAt":         payload.PublishedAt,
		},
	}
	if err := p.Client.UpsertRows(ctx, p.DataExtensionKey, []marketingcloud.Row{row}); err != nil {
		return outbox.Ack{}, err
	}
	// The mock does not model individual customers, so the segment code
	// stands in for the contact key of the journey entry.
	entry := marketingcloud.JourneyEntry{
		ContactKey:         payload.Audience.SegmentCode,
		EventDefinitionKey: p.EventDefinitionKey,
		Data: map[string]any{
			"OfferId":             payload.OfferID,
			"Version":             payload.Version,
			"SegmentCode":         payload.Audience.SegmentCode,
			"Channels":            payload.Audience.Channels,
			"ControlGroupPercent": payload.Audience.ControlGroupPercent,
		},
	}
	return outbox.Ack{}, p.Client.EnterJourney(ctx, entry)
}

// Router sends each event type to its publisher.
type Router struct {
	Offers    Publisher
	Audiences Publisher
}

// Publish delivers ev with the publisher for its type.
func (r Router) Publish(ctx context.Context, ev outbox.Event) (outbox.Ack, error) {
	switch ev.EventType {
	case EventTypeOfferPublished:
		return r.Offers.Publish(ctx, ev)
	case EventTypeAudienceDelivery:
		return r.Audiences.Publish(ctx, ev)
	default:
		return outbox.Ack{}, &PermanentError{Reason: fmt.Sprintf("unsupported event type %q", ev.EventType)}
	}
}

func decodePayload(ev outbox.Event) (offerPayload, error) {
	var p offerPayload
	if ev.EventType != EventTypeOfferPublished {
		return p, &PermanentError{Reason: fmt.Sprintf("unsupported event type %q", ev.EventType)}
	}
	if err := json.Unmarshal(ev.Payload, &p); err != nil {
		return p, &PermanentError{Reason: "payload is not valid JSON: " + err.Error()}
	}
	var missing []string
	if p.OfferID == "" {
		missing = append(missing, "offerId")
	}
	if p.Version <= 0 {
		missing = append(missing, "version")
	}
	if p.Offer.Name == "" {
		missing = append(missing, "offer.name")
	}
	if p.Audience.SegmentCode == "" {
		missing = append(missing, "audience.segmentCode")
	}
	if len(missing) > 0 {
		return p, &PermanentError{Reason: "payload is missing " + strings.Join(missing, ", ")}
	}
	return p, nil
}

func sortedStrings(s []string) []string {
	out := append([]string(nil), s...)
	sort.Strings(out)
	return out
}

// retryable reports whether a delivery error is worth another attempt.
func retryable(err error) bool {
	var perm *PermanentError
	if errors.As(err, &perm) {
		return false
	}
	return marketingcloud.IsRetryable(err)
}
