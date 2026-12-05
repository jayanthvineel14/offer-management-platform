// Command mock-mc runs a local stand-in for the Marketing Cloud REST API.
//
// Besides the token, data extension (upsert and count) and journey endpoints
// it offers:
//
//	POST /admin/fail            {"count": 3, "status": 503, "operation": "rowset"}
//	                            fail the next N calls of one operation (rowset, journey, count) or of any
//	POST /admin/drop-rows       {"count": 5}  accept the next N upserted rows without storing them
//	POST /admin/expire-tokens   invalidate all issued tokens
//	GET  /admin/state           rows, journey entries and request counters (?rows=none for counts only)
//	GET  /admin/audience        ?runId=&offerId=&channel=  customer keys stored for one audience
//
// "mock-mc healthcheck" probes a running server's /healthz and exits 0 or 1.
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
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/mockmc"
)

func main() {
	if len(os.Args) > 1 && os.Args[1] == "healthcheck" {
		os.Exit(healthcheck.Run(config.ListenAddr(os.LookupEnv, "MOCK_MC_ADDR", config.DefaultMockListenAddr), "/healthz"))
	}
	if err := run(); err != nil {
		slog.Error("mock-mc stopped", "error", err.Error())
		os.Exit(1)
	}
}

func run() error {
	cfg, err := config.LoadMock(os.LookupEnv)
	if err != nil {
		return fmt.Errorf("invalid configuration: %w", err)
	}
	logger := slog.New(slog.NewJSONHandler(os.Stdout, nil))
	slog.SetDefault(logger)

	mc := mockmc.New(mockmc.Config{
		ClientID:     cfg.ClientID,
		ClientSecret: cfg.ClientSecret,
		TokenTTL:     cfg.TokenTTL,
	})
	if cfg.FailFirst > 0 {
		mc.FailNext(cfg.FailFirst, cfg.FailStatus)
	}

	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		logger.Info("request", "method", r.Method, "path", r.URL.Path)
		mc.ServeHTTP(w, r)
	})
	srv := &http.Server{Addr: cfg.ListenAddr, Handler: handler, ReadHeaderTimeout: 5 * time.Second}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	serverErr := make(chan error, 1)
	go func() { serverErr <- srv.ListenAndServe() }()
	logger.Info("mock Marketing Cloud listening", "addr", cfg.ListenAddr, "fail_first", cfg.FailFirst)

	select {
	case err := <-serverErr:
		if errors.Is(err, http.ErrServerClosed) {
			return nil
		}
		return err
	case <-ctx.Done():
	}
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	return srv.Shutdown(shutdownCtx)
}
