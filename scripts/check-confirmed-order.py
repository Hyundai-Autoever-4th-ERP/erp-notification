"""격리된 로컬 테스트에서 지정한 DRAFT 발주를 확정하고 알림 재전송을 검증한다."""
import argparse
import json
import os
from datetime import datetime
from urllib.parse import quote
from urllib.request import Request, urlopen
from zoneinfo import ZoneInfo


def call(url, token, method="GET", body=None):
    headers = {"Authorization": "Bearer " + token}
    payload = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        payload = json.dumps(body).encode()
    with urlopen(Request(url, data=payload, headers=headers, method=method), timeout=10) as response:
        api = json.load(response)
    if api["success"] is not True:
        raise RuntimeError("API 요청 실패")
    return api["data"]


def check_order(po_number):
    buyer = os.environ["BUYER_TOKEN"]
    publisher = os.environ["PUBLISHER_TOKEN"]
    recipient = os.environ["RECIPIENT_TOKEN"]
    procurement = os.getenv("PROCUREMENT_URL", "http://127.0.0.1:8084")
    notification = os.getenv("NOTIFICATION_URL", "http://127.0.0.1:8080")
    order_url = procurement + "/api/v1/purchase-orders/" + quote(po_number, safe="")
    call(order_url + "/confirm", buyer, "POST")
    order = call(order_url, buyer)
    if order["status"] != "CONFIRMED" or order["poNumber"] != po_number:
        raise RuntimeError("발주 확정 저장 결과 불일치")

    confirmed_at = datetime.fromisoformat(order["confirmedAt"])
    if confirmed_at.tzinfo is None:
        confirmed_at = confirmed_at.replace(tzinfo=ZoneInfo("Asia/Seoul"))
    event = {
        "eventId": "PO_CONFIRMED:" + po_number,
        "type": "PO_CONFIRMED",
        "recipientEmployeeNumber": order["createdBy"],
        "sourceType": "PO",
        "sourceId": po_number,
        "occurredAt": confirmed_at.isoformat(),
    }
    for _ in range(2):
        call(notification + "/internal/notifications/events", publisher, "POST", event)

    matches = []
    page = 0
    while True:
        inbox = call(f"{notification}/api/v1/notifications?page={page}&size=100", recipient)
        matches.extend(row for row in inbox["content"] if row["sourceId"] == po_number
                       and row["sourceType"] == "PO" and row["type"] == "PO_CONFIRMED"
                       and row["recipientEmployeeNumber"] == order["createdBy"])
        page += 1
        if page >= inbox["totalPages"]:
            break
    if len(matches) != 1:
        raise RuntimeError(f"{po_number}: 발주 확정 알림 {len(matches)}건 (기대 1건)")
    print(f"{po_number}: 확정 저장 확인, 동일 이벤트 2회 접수, 작성자 알림함 1건")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("po_number", help="테스트용 DRAFT 발주번호")
    check_order(parser.parse_args().po_number)
