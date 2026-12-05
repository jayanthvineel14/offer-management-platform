// Package idempotency remembers which outbox events were already delivered,
// so a redelivered event (for example after a lost ack) is never sent to
// Marketing Cloud a second time.
package idempotency

import (
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"sync"
	"time"
)

// FileStore keeps processed idempotency keys in memory and persists them to a
// JSON file. Every write goes to a temporary file in the same directory that
// is then renamed over the target, so a crash never leaves a half-written file.
type FileStore struct {
	path string

	mu   sync.Mutex
	keys map[string]time.Time
}

type fileFormat struct {
	Keys map[string]time.Time `json:"keys"`
}

// Open loads the store from path. A missing file yields an empty store.
func Open(path string) (*FileStore, error) {
	s := &FileStore{path: path, keys: make(map[string]time.Time)}
	data, err := os.ReadFile(path)
	if errors.Is(err, fs.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, fmt.Errorf("read idempotency store: %w", err)
	}
	var f fileFormat
	if err := json.Unmarshal(data, &f); err != nil {
		return nil, fmt.Errorf("parse idempotency store %s: %w", path, err)
	}
	for k, v := range f.Keys {
		s.keys[k] = v
	}
	return s, nil
}

// Seen reports whether key was already processed.
func (s *FileStore) Seen(key string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	_, ok := s.keys[key]
	return ok
}

// Len returns the number of processed keys.
func (s *FileStore) Len() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.keys)
}

// MarkProcessed records key and persists the store. If persisting fails the
// key is still kept in memory, so this process will not resend the event, and
// the error is returned so the caller can report it.
func (s *FileStore) MarkProcessed(key string, at time.Time) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, ok := s.keys[key]; ok {
		return nil
	}
	s.keys[key] = at.UTC()
	return s.persistLocked()
}

func (s *FileStore) persistLocked() error {
	data, err := json.MarshalIndent(fileFormat{Keys: s.keys}, "", "  ")
	if err != nil {
		return fmt.Errorf("encode idempotency store: %w", err)
	}
	dir := filepath.Dir(s.path)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return fmt.Errorf("create state directory: %w", err)
	}
	tmp, err := os.CreateTemp(dir, filepath.Base(s.path)+".tmp-*")
	if err != nil {
		return fmt.Errorf("create temp file: %w", err)
	}
	tmpName := tmp.Name()
	cleanup := func() { _ = os.Remove(tmpName) }

	if _, err := tmp.Write(data); err != nil {
		_ = tmp.Close()
		cleanup()
		return fmt.Errorf("write temp file: %w", err)
	}
	if err := tmp.Sync(); err != nil {
		_ = tmp.Close()
		cleanup()
		return fmt.Errorf("sync temp file: %w", err)
	}
	if err := tmp.Close(); err != nil {
		cleanup()
		return fmt.Errorf("close temp file: %w", err)
	}
	if err := os.Rename(tmpName, s.path); err != nil {
		cleanup()
		return fmt.Errorf("replace idempotency store: %w", err)
	}
	syncDir(dir)
	return nil
}

// syncDir flushes the directory entry after a rename. It is best effort:
// some platforms do not support syncing directories.
func syncDir(dir string) {
	d, err := os.Open(dir)
	if err != nil {
		return
	}
	_ = d.Sync()
	_ = d.Close()
}
