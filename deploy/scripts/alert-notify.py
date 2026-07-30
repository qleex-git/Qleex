#!/usr/bin/env python3
"""Doставка алертов Prometheus на почту через API Yandex Postbox.

Почему не Alertmanager (аудит прода 2026-07-30). Штатный `alertmanager.yml.tmpl`
умеет два канала: Telegram (владелец отложил; из РФ api.telegram.org и так
недоступен) и SMTP. SMTP у Postbox требует отдельных учёток, которые заводятся
только в консоли Yandex Cloud: статический ключ отвергается (538), пароль,
выведенный по алгоритму SES v4, — тоже (535). Зато API Postbox работает: через
него бэкенд шлёт всю продуктовую почту.

Поэтому канал доставки собран на том, что ГАРАНТИРОВАННО работает, а не на том,
что должно бы. Alertmanager остаётся не поднят; когда появятся SMTP-креды или
вернётся Telegram, этот скрипт снимается одной строкой в cron.

Поведение:
  * шлёт письмо ТОЛЬКО при изменении набора горящих алертов — новые FIRING и
    погасшие RESOLVED. Если ничего не изменилось, молчит (иначе письмо раз в
    10 минут перестанут читать через день — ровно так умер индикатор свежести
    бэкапа, который вечно висел в critical);
  * состояние хранит в STATE_FILE, поэтому переживает перезапуск;
  * любая ошибка логируется и НЕ роняет cron: недоступный Prometheus не должен
    порождать поток писем.

Запуск: deploy/scripts/run-with-env.sh /opt/qleex/.env.prod deploy/scripts/alert-notify.py
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import urllib.request
from pathlib import Path

PROMETHEUS_URL = os.environ.get("PROMETHEUS_URL", "http://127.0.0.1:9090")
STATE_FILE = Path(os.environ.get("ALERT_STATE_FILE", "/var/lib/qleex/alert-state.json"))
MAIL_TO = os.environ.get("ALERT_EMAIL_TO", "")
MAIL_FROM = os.environ.get("ALERT_EMAIL_FROM", "noreply@qleex.com")
POSTBOX_ENDPOINT = os.environ.get("POSTBOX_ENDPOINT", "https://postbox.cloud.yandex.net")


def log(msg: str) -> None:
    print(msg, flush=True)


def fetch_firing() -> dict[str, dict]:
    """{fingerprint: alert} по всем алертам в состоянии firing."""
    with urllib.request.urlopen(f"{PROMETHEUS_URL}/api/v1/alerts", timeout=15) as resp:
        payload = json.load(resp)
    out: dict[str, dict] = {}
    for alert in payload.get("data", {}).get("alerts", []):
        if alert.get("state") != "firing":
            continue
        labels = alert.get("labels", {})
        # Отпечаток включает ВСЕ метки: два инстанса одного правила — разные алерты.
        fingerprint = "|".join(f"{k}={v}" for k, v in sorted(labels.items()))
        out[fingerprint] = alert
    return out


def describe(alert: dict) -> str:
    labels = alert.get("labels", {})
    ann = alert.get("annotations", {})
    parts = [
        f"  {labels.get('alertname', '?')} [{labels.get('severity', 'unknown')}]",
        f"    summary: {ann.get('summary', '—')}",
    ]
    if ann.get("description"):
        parts.append(f"    details: {ann['description']}")
    if alert.get("activeAt"):
        parts.append(f"    since:   {alert['activeAt']}")
    extra = {k: v for k, v in labels.items() if k not in ("alertname", "severity")}
    if extra:
        parts.append("    labels:  " + ", ".join(f"{k}={v}" for k, v in sorted(extra.items())))
    return "\n".join(parts)


def send_email(subject: str, body: str) -> bool:
    if not MAIL_TO:
        log("ALERT_EMAIL_TO не задан — письмо не отправлено")
        return False
    content = {
        "Simple": {
            "Subject": {"Data": subject, "Charset": "UTF-8"},
            "Body": {"Text": {"Data": body, "Charset": "UTF-8"}},
        }
    }
    env = dict(os.environ)
    # Postbox — SES-совместимый API. Ключи те же, которыми шлёт бэкенд.
    env["AWS_ACCESS_KEY_ID"] = os.environ.get("POSTBOX_ACCESS_KEY", "")
    env["AWS_SECRET_ACCESS_KEY"] = os.environ.get("POSTBOX_SECRET_KEY", "")
    env["AWS_DEFAULT_REGION"] = os.environ.get("POSTBOX_REGION", "ru-central1")
    # На VM Яндекса metadata-сервер отдаёт битый регион `ru-central1-` (см. backup-cold.sh).
    env["AWS_EC2_METADATA_DISABLED"] = "true"

    with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False, encoding="utf-8") as fh:
        json.dump(content, fh, ensure_ascii=False)
        content_path = fh.name
    try:
        result = subprocess.run(
            [
                "aws", "--endpoint-url", POSTBOX_ENDPOINT, "sesv2", "send-email",
                "--from-email-address", MAIL_FROM,
                "--destination", f"ToAddresses={MAIL_TO}",
                "--content", f"file://{content_path}",
            ],
            env=env, capture_output=True, text=True, timeout=60,
        )
    finally:
        os.unlink(content_path)

    if result.returncode != 0:
        log(f"отправка не удалась: {result.stderr.strip()[:300]}")
        return False
    log(f"отправлено: {subject}")
    return True


def main() -> int:
    try:
        firing = fetch_firing()
    except Exception as exc:  # noqa: BLE001 — cron не должен падать из-за недоступного Prometheus
        log(f"Prometheus недоступен: {type(exc).__name__}: {exc}")
        return 0

    previous: dict[str, dict] = {}
    if STATE_FILE.exists():
        try:
            previous = json.loads(STATE_FILE.read_text(encoding="utf-8"))
        except Exception as exc:  # noqa: BLE001 — битый стейт лечится перезаписью
            log(f"состояние нечитаемо ({exc}), считаем пустым")

    new_keys = [k for k in firing if k not in previous]
    resolved_keys = [k for k in previous if k not in firing]

    if not new_keys and not resolved_keys:
        log(f"без изменений (горит: {len(firing)})")
    else:
        lines: list[str] = []
        severities = set()
        if new_keys:
            lines.append(f"ЗАГОРЕЛОСЬ ({len(new_keys)}):")
            for key in new_keys:
                lines.append(describe(firing[key]))
                severities.add(firing[key].get("labels", {}).get("severity", "unknown"))
            lines.append("")
        if resolved_keys:
            lines.append(f"ПОГАСЛО ({len(resolved_keys)}):")
            for key in resolved_keys:
                lines.append(describe(previous[key]))
            lines.append("")
        lines.append(f"Сейчас горит всего: {len(firing)}")
        lines.append(f"Панели: ssh -L 9090:127.0.0.1:9090 -L 3001:127.0.0.1:3001 ubuntu@<vm>")

        tag = "CRITICAL" if "critical" in severities else ("WARNING" if new_keys else "RESOLVED")
        subject = f"[Qleex {tag}] +{len(new_keys)} / -{len(resolved_keys)} (горит {len(firing)})"
        send_email(subject, "\n".join(lines))

    STATE_FILE.parent.mkdir(parents=True, exist_ok=True)
    STATE_FILE.write_text(json.dumps(firing, ensure_ascii=False), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
