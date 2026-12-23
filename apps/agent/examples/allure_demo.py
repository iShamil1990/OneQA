"""Local launcher for a disposable OneQA project. Intentionally reports one failure."""

from base64 import b64decode
import json
import os
from pathlib import Path
from uuid import uuid4

if "ONEQA_AGENT_TOKEN" in os.environ:
    raise RuntimeError("The launcher must not receive the agent token")
directory = Path(os.environ["ONEQA_ALLURE_DIR"])
if str(directory) != os.environ["VANESSA_allurepath"] or os.environ["VANESSA_allurecreatereport"] != "true":
    raise RuntimeError("Missing Allure settings")


def write(name, value):
    with (directory / name).open("x", encoding="utf-8-sig") as file:
        json.dump(value, file, ensure_ascii=False)


feature = [{"name": "feature", "value": "Заказ клиента"}]
passed, failed = str(uuid4()), str(uuid4())
write(f"{passed}-result.json", {
    "uuid": passed, "name": "Открытие заказа", "labels": feature, "status": "passed",
    "start": 1000, "stop": 1050, "steps": [
        {"name": "Я открываю заказ", "status": "passed", "start": 1000, "stop": 1050}
    ]
})

screen = {"name": "Окно 1С", "source": f"{uuid4()}-attachment.png", "type": "image/png"}
log = {"name": "Журнал", "source": f"{uuid4()}-attachment.txt", "type": "text/plain"}
(directory / screen["source"]).write_bytes(b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="))
(directory / log["source"]).write_bytes("Ожидалось 100, получено 90".encode("utf-8"))
write(f"{failed}-container.json", {
    "uuid": str(uuid4()), "children": [failed],
    "befores": [{"name": "Подключение клиента", "status": "passed", "start": 1100, "stop": 1110}]
})
write(f"{failed}-result.json", {
    "uuid": failed, "name": "Сумма заказа", "labels": feature,
    "status": "failed", "statusDetails": {"message": "Сумма не совпала"},
    "start": 1100, "stop": 1400, "attachments": [screen],
    "steps": [{"name": "Проверка суммы", "status": "failed", "steps": [
        {"name": "Тогда сумма равна 100", "status": "broken", "start": 1125, "stop": 1400,
         "statusDetails": {"message": "Получено 90"}, "attachments": [screen, log]}
    ]}]
})
