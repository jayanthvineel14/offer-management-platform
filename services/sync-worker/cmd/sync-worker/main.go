// Command sync-worker relays events from the offer-service outbox to
// Marketing Cloud: offer.published events and audience.delivery events for
// decided audiences.
//
// "sync-worker healthcheck" probes a running worker's /healthz and exits 0 or 1;
// the container image uses it as its HEALTHCHECK.
package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/config"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/healthcheck"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/idempotency"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/marketingcloud"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/metrics"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/outbox"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/retry"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/worker"
)

func main() {
	if len(os.Args) > 1 && os.Args[1] == "healthcheck" {
		os.Exit(healthcheck.Run(config.ListenAddr(os.LookupEnv, "LISTEN_ADDR", config.DefaultWorkerListenAddr), "/healthz"))
	}
	if err := run(); err != nil {
		slog.Error("sync-worker stopped", "error", err.Error())
		os.Exit(1)
	}
}

func run() error {
	cfg, err := config.LoadWorker(os.LookupEnv)
	if err != nil {
		return fmt.Errorf("invalid configuration: %w", err)
	}
	logger := slog.New(slog.NewJSONHandler(os.Stdout, &slog.HandlerOptions{Level: cfg.LogLevel}))
	slog.SetDefault(logger)

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	store, err := idempotency.Open(cfg.StateFile)
	if err != nil {
		return err
	}
	httpClient := &http.Client{Timeout: cfg.HTTPTimeout}
	reg := &metrics.Registry{}

	mc := marketingcloud.NewClient(marketingcloud.Config{
		AuthURL:      cfg.MCAuthURL,
		RestURL:      cfg.MCRestURL,
		ClientID:     cfg.MCClientID,
		ClientSecret: cfg.MCClientSecret,
		AccountID:    cfg.MCAccountID,
	}, httpClient, nil)
	w := &worker.Worker{
		Outbox: outbox.NewClient(cfg.OfferServiceURL, httpClient),
		Publisher: worker.Router{
			Offers: &worker.MarketingCloudPublisher{
				Client:             mc,
				DataExtensionKey:   cfg.DataExtensionKey,
				EventDefinitionKey: cfg.EventDefinitionKey,
			},
			Audiences: &worker.AudiencePublisher{
				Client:             mc,
				RunsDir:            cfg.RunsDir,
				DataExtensionKey:   cfg.AudienceDataExtensionKey,
				EventDefinitionKey: cfg.AudienceEventDefinitionKey,
				BatchSize:          cfg.AudienceBatchSize,
				Metrics:            reg,
			},
		},
		Group:         worker.AudienceRunID,
		Store:         store,
		Metrics:       reg,
		Backoff:       retry.Backoff{Base: cfg.BackoffBase, Max: cfg.BackoffMax},
		MaxAttempts:   cfg.MaxAttempts,
		BatchSize:     cfg.BatchSize,
		PollInterval:  cfg.PollInterval,
		ReportTimeout: cfg.HTTPTimeout,
		Logger:        logger,
	}

	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", func(rw http.ResponseWriter, _ *http.Request) {
		rw.Header().Set("Content-Type", "application/json")
		_, _ = rw.Write([]byte(`{"status":"ok"}`))
	})
	mux.Handle("GET /metrics", reg.Handler())
	srv := &http.Server{Addr: cfg.ListenAddr, Handler: mux, ReadHeaderTimeout: 5 * time.Second}

	serverErr := make(chan error, 1)
	go func() {
		if err := srv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			serverErr <- err
		}
	}()

	workerDone := make(chan error, 1)
	go func() { workerDone <- w.Run(ctx) }()

	logger.Info("sync-worker started",
		"listen_addr", cfg.ListenAddr,
		"offer_service_url", cfg.OfferServiceURL,
		"poll_interval", cfg.PollInterval.String(),
		"max_attempts", cfg.MaxAttempts,
		"runs_dir", cfg.RunsDir,
		"known_keys", store.Len(),
	)

	var runErr error
	select {
	case <-ctx.Done():
		logger.Info("shutdown signal received; finishing the current event")
	case runErr = <-serverErr:
		logger.Error("health server failed", "error", runErr.Error())
		stop()
	}

	if err := <-workerDone; err != nil && runErr == nil {
		runErr = err
	}
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil && runErr == nil {
		runErr = err
	}
	logger.Info("sync-worker stopped")
	return runErr
}
