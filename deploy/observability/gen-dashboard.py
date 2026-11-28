"""Generates the exam-day dashboard (PRD NFR-11). Edit this file, then run:

    python deploy/observability/gen-dashboard.py deploy/observability/grafana/dashboards/exam-day.json
"""
import io
import json
import sys

DS = {"type": "prometheus", "uid": "prometheus"}
panels = []
pid = [0]


def nid():
    pid[0] += 1
    return pid[0]


def thresholds(*steps):
    return {"mode": "absolute", "steps": [{"color": c, "value": v} for c, v in steps]}


def row(title, y):
    panels.append({"type": "row", "title": title, "id": nid(), "collapsed": False,
                   "gridPos": {"x": 0, "y": y, "w": 24, "h": 1}, "panels": []})


def stat(title, x, y, w, exprs, unit="short", th=None, desc=""):
    panels.append({
        "type": "stat", "title": title, "id": nid(), "description": desc, "datasource": DS,
        "gridPos": {"x": x, "y": y, "w": w, "h": 4},
        "targets": [{"refId": chr(65 + i), "expr": e, "legendFormat": l, "instant": True}
                    for i, (e, l) in enumerate(exprs)],
        "fieldConfig": {"defaults": {"unit": unit, "decimals": 0,
                                     "thresholds": th or thresholds(("green", None))}, "overrides": []},
        "options": {"reduceOptions": {"calcs": ["lastNotNull"], "fields": "", "values": False},
                    "colorMode": "background", "graphMode": "none", "textMode": "value_and_name",
                    "justifyMode": "center", "orientation": "auto"},
    })


def ts(title, x, y, w, exprs, unit="short", desc="", threshold=None, h=8):
    defaults = {"unit": unit, "custom": {"lineWidth": 2, "fillOpacity": 10, "spanNulls": True,
                                         "showPoints": "never"}}
    if threshold is not None:
        defaults["thresholds"] = thresholds(("green", None), ("red", threshold))
        defaults["custom"]["thresholdsStyle"] = {"mode": "line+area"}
    panels.append({
        "type": "timeseries", "title": title, "id": nid(), "description": desc, "datasource": DS,
        "gridPos": {"x": x, "y": y, "w": w, "h": h},
        "targets": [{"refId": chr(65 + i), "expr": e, "legendFormat": l} for i, (e, l) in enumerate(exprs)],
        "fieldConfig": {"defaults": defaults, "overrides": []},
        "options": {"legend": {"displayMode": "list", "placement": "bottom", "showLegend": True},
                    "tooltip": {"mode": "multi", "sort": "desc"}},
    })


def p95(selector, window="1m"):
    return f"histogram_quantile(0.95, sum by (le) (rate({selector}[{window}])))"


START = 'http_server_requests_seconds_bucket{uri="/api/attempts/{attemptId}/start"}'
SECTION = 'http_server_requests_seconds_bucket{uri="/api/attempts/{attemptId}/sections/{ordinal}"}'
# Idle partitions report NaN; ">= 0" drops them so max() stays a number.
LAG = ('max by (group) (label_replace(kafka_consumer_fetch_manager_records_lag_max >= 0, '
       '"group", "$1", "client_id", "consumer-(.+)-[0-9]+"))')

y = 0
row("Exam now", y)
y += 1
stat("In progress", 0, y, 4, [('max(exam_attempts_active{state="IN_PROGRESS"})', "attempts")],
     desc="Attempts currently IN_PROGRESS across the platform.")
stat("Paused by proctor", 4, y, 3, [('max(exam_attempts_active{state="PAUSED_BY_PROCTOR"})', "paused")],
     th=thresholds(("green", None), ("yellow", 1)))
stat("App replicas serving", 7, y, 3, [('count(up{job="app"} == 1) or vector(0)', "replicas")],
     th=thresholds(("red", None), ("green", 2)), desc="NFR-1: two replicas; one alone has no headroom.")
stat("WebSocket sessions", 10, y, 4, [("sum(ws_sessions)", "sessions")])
stat("Outbox backlog", 14, y, 3, [("max(outbox_backlog)", "events")],
     th=thresholds(("green", None), ("yellow", 100), ("red", 500)),
     desc="Events not yet in Kafka. Grows while Kafka is down; exam taking is unaffected.")
stat("Snapshots", 17, y, 7, [('max(snapshot_job_progress{kind="pending"})', "pending"),
                             ('max(snapshot_job_progress{kind="failed"})', "failed")],
     th=thresholds(("green", None), ("red", 1)),
     desc="Paper snapshots of exams whose job is running (SNP-3). Failed ones are retried from the exam page.")
y += 4

row("Latency and errors (NFR-2)", y)
y += 1
ts("Answer save ack", 0, y, 12, [
    (p95('exam_answer_save_latency_seconds_bucket{outcome="acked"}'), "p95"),
    ("histogram_quantile(0.5, sum by (le) (rate(exam_answer_save_latency_seconds_bucket{outcome=\"acked\"}[1m])))", "p50"),
], unit="s", threshold=0.3, desc="NFR-2: p95 at or below 300 ms.")
ts("Start and section fetch p95", 12, y, 12, [
    (p95(START, "5m"), "start (target 2 s)"),
    (p95(SECTION, "5m"), "section (target 800 ms)"),
], unit="s", threshold=0.8)
y += 8
ts("Saves per second", 0, y, 8, [
    ("sum by (outcome) (rate(exam_answer_save_latency_seconds_count[1m]))", "{{outcome}}"),
], unit="reqps")
ts("Save rejections by reason", 8, y, 8, [
    ("sum by (reason) (rate(exam_answer_save_rejected_total[5m]))", "{{reason}}"),
], unit="reqps", desc="late: past deadline + 5 s (SAV-5); session_revoked: another device took over (AUTH-6).")
ts("API responses by status", 16, y, 8, [
    ('sum by (status) (rate(http_server_requests_seconds_count{uri!~"/actuator.*"}[1m]))', "{{status}}"),
], unit="reqps")
y += 8

row("Integrity and events", y)
y += 1
ts("Flags per minute by code", 0, y, 12, [
    ("sum by (code) (increase(proctoring_flags_total[1m]))", "{{code}}"),
], desc="A burst of HEARTBEAT_LOST across many candidates usually means an infrastructure problem, not cheating.")
ts("Kafka consumer lag by group", 12, y, 12, [(LAG, "{{group}}")])
y += 8
ts("Outbox publish latency p95", 0, y, 12, [(p95("outbox_publish_latency_seconds_bucket", "5m"), "p95")], unit="s")
ts("Rate-limit rejections by policy", 12, y, 12, [
    ("sum by (policy) (rate(ratelimit_rejected_total[5m]))", "{{policy}}"),
], unit="reqps")
y += 8

row("Infrastructure", y)
y += 1
ts("JVM heap used", 0, y, 8, [
    ('sum by (instance) (jvm_memory_used_bytes{area="heap"}) / sum by (instance) (jvm_memory_max_bytes{area="heap"})',
     "{{instance}}"),
], unit="percentunit", threshold=0.9)
ts("DB pool per replica", 8, y, 8, [
    ("max by (instance) (hikaricp_connections_active)", "active {{instance}}"),
    ("max by (instance) (hikaricp_connections_pending)", "waiting {{instance}}"),
])
ts("PostgreSQL connections", 16, y, 8, [
    ("sum(pg_stat_activity_count)", "in use"),
    ("max(pg_settings_max_connections)", "max"),
])
y += 8
ts("Redis memory", 0, y, 8, [
    ("redis_memory_used_bytes", "used"),
    ("redis_memory_max_bytes", "maxmemory (noeviction)"),
], unit="bytes")
ts("Disk free", 8, y, 8, [
    ('min by (mountpoint) (node_filesystem_avail_bytes{fstype!~"tmpfs|overlay|squashfs|nsfs"} / '
     'node_filesystem_size_bytes{fstype!~"tmpfs|overlay|squashfs|nsfs"})', "{{mountpoint}}"),
], unit="percentunit")
stat("Hours since last backup", 16, y, 8, [
    ("(time() - max by (kind) (exam_backup_last_success_timestamp_seconds)) / 3600", "{{kind}}"),
], unit="h", th=thresholds(("green", None), ("yellow", 25), ("red", 26)),
     desc="Written by deploy/scripts/backup.sh and restore-drill.sh (docs/RUNBOOK.md).")
panels[-1]["fieldConfig"]["defaults"]["decimals"] = 1

dashboard = {
    "uid": "exam-day",
    "title": "Exam day",
    "description": "PRD NFR-11: live state of exams, NFR-2 latencies, integrity signals, events and infrastructure.",
    "tags": ["exam-platform"],
    "timezone": "browser",
    "schemaVersion": 39,
    "version": 1,
    "editable": False,
    "refresh": "15s",
    "time": {"from": "now-3h", "to": "now"},
    "panels": panels,
    "links": [{"title": "Logs (Loki)", "type": "link", "url": "/explore?left=%7B%22datasource%22:%22loki%22%7D"}],
}
io.open(sys.argv[1], "w", encoding="utf-8", newline="\n").write(json.dumps(dashboard, indent=2) + "\n")
print(f"{len(panels)} panels")
