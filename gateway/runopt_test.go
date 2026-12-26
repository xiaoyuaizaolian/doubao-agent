package main

import (
	"os"
	"testing"
)

func TestPrintOptimizationReport(t *testing.T) {
	r := optimizationReport(100)
	_ = os.WriteFile("/tmp/optimization-report.txt", []byte(r), 0644)
	t.Log("\n" + r)
}
