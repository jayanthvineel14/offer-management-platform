package idempotency

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestMissingFileGivesEmptyStore(t *testing.T) {
	s, err := Open(filepath.Join(t.TempDir(), "keys.json"))
	if err != nil {
		t.Fatalf("Open: %v", err)
	}
	if s.Len() != 0 || s.Seen("a:1") {
		t.Fatal("expected empty store")
	}
}

func TestKeysSurviveReopen(t *testing.T) {
	path := filepath.Join(t.TempDir(), "state", "keys.json")
	s, err := Open(path)
	if err != nil {
		t.Fatalf("Open: %v", err)
	}
	if err := s.MarkProcessed("offer-1:1", time.Now()); err != nil {
		t.Fatalf("MarkProcessed: %v", err)
	}
	if err := s.MarkProcessed("offer-1:1", time.Now()); err != nil {
		t.Fatalf("second MarkProcessed: %v", err)
	}
	if err := s.MarkProcessed("offer-2:3", time.Now()); err != nil {
		t.Fatalf("MarkProcessed: %v", err)
	}

	reopened, err := Open(path)
	if err != nil {
		t.Fatalf("reopen: %v", err)
	}
	if !reopened.Seen("offer-1:1") || !reopened.Seen("offer-2:3") {
		t.Fatal("keys were not persisted")
	}
	if reopened.Seen("offer-3:1") {
		t.Fatal("unexpected key")
	}
	if reopened.Len() != 2 {
		t.Fatalf("Len = %d, want 2", reopened.Len())
	}
}

func TestWriteLeavesNoTempFiles(t *testing.T) {
	dir := t.TempDir()
	s, err := Open(filepath.Join(dir, "keys.json"))
	if err != nil {
		t.Fatalf("Open: %v", err)
	}
	for _, k := range []string{"a:1", "b:1", "c:2"} {
		if err := s.MarkProcessed(k, time.Now()); err != nil {
			t.Fatalf("MarkProcessed: %v", err)
		}
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 1 || entries[0].Name() != "keys.json" {
		names := make([]string, 0, len(entries))
		for _, e := range entries {
			names = append(names, e.Name())
		}
		t.Fatalf("directory contains %s, want only keys.json", strings.Join(names, ", "))
	}
}

func TestCorruptFileIsReported(t *testing.T) {
	path := filepath.Join(t.TempDir(), "keys.json")
	if err := os.WriteFile(path, []byte("{not json"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := Open(path); err == nil {
		t.Fatal("expected an error for a corrupt file")
	}
}
