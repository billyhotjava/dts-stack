window.ERP_DEMO = {
  "asOf": "2026-11-11",
  "currency": "CNY",
  "tax": "示例含税",
  "projects": [
    {
      "id": "PB-2026-01",
      "name": "测量装置研制（示例）"
    },
    {
      "id": "PB-2026-02",
      "name": "控制系统研制（示例）"
    },
    {
      "id": "PB-2026-03",
      "name": "材料验证平台（示例）"
    }
  ],
  "materials": [
    {
      "id": "M-001",
      "name": "精密结构件",
      "unit": "件",
      "priceCents": 125000
    },
    {
      "id": "M-002",
      "name": "控制模块",
      "unit": "套",
      "priceCents": 1800000
    },
    {
      "id": "M-003",
      "name": "专用电缆",
      "unit": "米",
      "priceCents": 8800
    },
    {
      "id": "M-004",
      "name": "采集板卡",
      "unit": "件",
      "priceCents": 360000
    },
    {
      "id": "M-005",
      "name": "连接组件",
      "unit": "套",
      "priceCents": 95000
    },
    {
      "id": "M-006",
      "name": "传感器",
      "unit": "件",
      "priceCents": 280000
    },
    {
      "id": "M-007",
      "name": "光纤线缆",
      "unit": "米",
      "priceCents": 12500
    },
    {
      "id": "M-008",
      "name": "电源模块",
      "unit": "套",
      "priceCents": 680000
    }
  ],
  "pbs": [
    {
      "code": "PBS-1",
      "name": "测量装置研制",
      "parent": null,
      "project": "PB-2026-01",
      "version": "示例快照 1"
    },
    {
      "code": "PBS-1-1",
      "name": "结构与装配",
      "parent": "PBS-1",
      "project": "PB-2026-01",
      "version": "示例快照 1"
    },
    {
      "code": "PBS-1-2",
      "name": "控制与采集",
      "parent": "PBS-1",
      "project": "PB-2026-01",
      "version": "示例快照 1"
    },
    {
      "code": "PBS-1-3",
      "name": "线缆与连接",
      "parent": "PBS-1",
      "project": "PB-2026-01",
      "version": "示例快照 1"
    },
    {
      "code": "PBS-2",
      "name": "控制系统研制",
      "parent": null,
      "project": "PB-2026-02",
      "version": "示例快照 1"
    },
    {
      "code": "PBS-2-1",
      "name": "结构与装配",
      "parent": "PBS-2",
      "project": "PB-2026-02",
      "version": "示例快照 1"
    },
    {
      "code": "PBS-2-2",
      "name": "控制与采集",
      "parent": "PBS-2",
      "project": "PB-2026-02",
      "version": "示例快照 1"
    },
    {
      "code": "PBS-2-3",
      "name": "线缆与连接",
      "parent": "PBS-2",
      "project": "PB-2026-02",
      "version": "示例快照 1"
    },
    {
      "code": "PBS-3",
      "name": "材料验证平台",
      "parent": null,
      "project": "PB-2026-03",
      "version": "示例快照 1"
    },
    {
      "code": "PBS-3-1",
      "name": "结构与装配",
      "parent": "PBS-3",
      "project": "PB-2026-03",
      "version": "示例快照 1"
    },
    {
      "code": "PBS-3-2",
      "name": "控制与采集",
      "parent": "PBS-3",
      "project": "PB-2026-03",
      "version": "示例快照 1"
    },
    {
      "code": "PBS-3-3",
      "name": "线缆与连接",
      "parent": "PBS-3",
      "project": "PB-2026-03",
      "version": "示例快照 1"
    }
  ],
  "requests": [
    {
      "id": "PR-L-001",
      "no": "PR26-11",
      "project": "PB-2026-01",
      "material": "M-001",
      "quantity": 40,
      "priceCents": 125000,
      "amountCents": 5000000,
      "date": "2026-02-05",
      "pbs": "PBS-1-1",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-002",
      "no": "PR26-11",
      "project": "PB-2026-01",
      "material": "M-001",
      "quantity": 40,
      "priceCents": 125000,
      "amountCents": 5000000,
      "date": "2026-02-05",
      "pbs": "PBS-1-2",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-003",
      "no": "PR26-12",
      "project": "PB-2026-01",
      "material": "M-003",
      "quantity": 50,
      "priceCents": 8800,
      "amountCents": 440000,
      "date": "2026-03-05",
      "pbs": "PBS-1-3",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-004",
      "no": "PR26-12",
      "project": "PB-2026-01",
      "material": "M-004",
      "quantity": 55,
      "priceCents": 360000,
      "amountCents": 19800000,
      "date": "2026-03-05",
      "pbs": "PBS-1-1",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-005",
      "no": "PR26-21",
      "project": "PB-2026-02",
      "material": "M-005",
      "quantity": 60,
      "priceCents": 95000,
      "amountCents": 5700000,
      "date": "2026-04-05",
      "pbs": "PBS-2-2",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-006",
      "no": "PR26-21",
      "project": "PB-2026-02",
      "material": "M-006",
      "quantity": 65,
      "priceCents": 280000,
      "amountCents": 18200000,
      "date": "2026-04-05",
      "pbs": "PBS-2-3",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-007",
      "no": "PR26-22",
      "project": "PB-2026-02",
      "material": "M-007",
      "quantity": 70,
      "priceCents": 12500,
      "amountCents": 875000,
      "date": "2026-05-05",
      "pbs": "PBS-2-1",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-008",
      "no": "PR26-22",
      "project": "PB-2026-02",
      "material": "M-008",
      "quantity": 75,
      "priceCents": 680000,
      "amountCents": 51000000,
      "date": "2026-05-05",
      "pbs": "PBS-2-2",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-009",
      "no": "PR26-31",
      "project": "PB-2026-03",
      "material": "M-001",
      "quantity": 80,
      "priceCents": 125000,
      "amountCents": 10000000,
      "date": "2026-06-05",
      "pbs": "PBS-3-3",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-010",
      "no": "PR26-31",
      "project": "PB-2026-03",
      "material": "M-002",
      "quantity": 85,
      "priceCents": 1800000,
      "amountCents": 153000000,
      "date": "2026-06-05",
      "pbs": "PBS-3-1",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-011",
      "no": "PR26-32",
      "project": "PB-2026-03",
      "material": "M-003",
      "quantity": 90,
      "priceCents": 8800,
      "amountCents": 792000,
      "date": "2026-07-05",
      "pbs": "PBS-3-2",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-012",
      "no": "PR26-32",
      "project": "PB-2026-03",
      "material": "M-004",
      "quantity": 95,
      "priceCents": 360000,
      "amountCents": 34200000,
      "date": "2026-07-05",
      "pbs": "PBS-3-3",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-013",
      "no": "PR26-33",
      "project": "PB-2026-03",
      "material": "M-005",
      "quantity": 100,
      "priceCents": 95000,
      "amountCents": 9500000,
      "date": "2026-08-05",
      "pbs": "PBS-3-1",
      "purchasePath": "order"
    },
    {
      "id": "PR-L-DIRECT-01",
      "no": "PR26-DIRECT-01",
      "project": "PB-2026-02",
      "material": "M-006",
      "quantity": 12,
      "priceCents": 280000,
      "amountCents": 3360000,
      "date": "2026-08-05",
      "pbs": "PBS-2-2",
      "purchasePath": "contract-only"
    }
  ],
  "orders": [
    {
      "id": "PO-L-001",
      "no": "PO26-11",
      "reqId": "PR-L-001",
      "contract": "CT26-11",
      "project": "PB-2026-01",
      "material": "M-001",
      "quantity": 40,
      "priceCents": 121250,
      "amountCents": 4850000,
      "date": "2026-03-08",
      "plannedDate": "2026-04-18",
      "pbs": "PBS-1-1",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-002",
      "no": "PO26-11",
      "reqId": "PR-L-002",
      "contract": "CT26-11",
      "project": "PB-2026-01",
      "material": "M-001",
      "quantity": 35,
      "priceCents": 127500,
      "amountCents": 4462500,
      "date": "2026-03-08",
      "plannedDate": "2026-04-18",
      "pbs": "PBS-1-2",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-003",
      "no": "PO26-12",
      "reqId": "PR-L-003",
      "contract": "CT26-12",
      "project": "PB-2026-01",
      "material": "M-003",
      "quantity": 40,
      "priceCents": 8712,
      "amountCents": 348480,
      "date": "2026-04-08",
      "plannedDate": "2026-05-18",
      "pbs": "PBS-1-3",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-004",
      "no": "PO26-12",
      "reqId": "PR-L-004",
      "contract": "CT26-12",
      "project": "PB-2026-01",
      "material": "M-004",
      "quantity": 55,
      "priceCents": 374400,
      "amountCents": 20592000,
      "date": "2026-04-08",
      "plannedDate": "2026-05-18",
      "pbs": "PBS-1-1",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-005",
      "no": "PO26-21",
      "reqId": "PR-L-005",
      "contract": "CT26-21",
      "project": "PB-2026-02",
      "material": "M-005",
      "quantity": 55,
      "priceCents": 95000,
      "amountCents": 5225000,
      "date": "2026-05-08",
      "plannedDate": "2026-06-18",
      "pbs": "PBS-2-2",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-006",
      "no": "PO26-21",
      "reqId": "PR-L-006",
      "contract": "CT26-21",
      "project": "PB-2026-02",
      "material": "M-006",
      "quantity": 55,
      "priceCents": 274400,
      "amountCents": 15092000,
      "date": "2026-05-08",
      "plannedDate": "2026-06-18",
      "pbs": "PBS-2-3",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-007",
      "no": "PO26-22",
      "reqId": "PR-L-007",
      "contract": "CT26-22",
      "project": "PB-2026-02",
      "material": "M-007",
      "quantity": 70,
      "priceCents": 12625,
      "amountCents": 883750,
      "date": "2026-06-08",
      "plannedDate": "2026-07-18",
      "pbs": "PBS-2-1",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-008",
      "no": "PO26-22",
      "reqId": "PR-L-008",
      "contract": "CT26-22",
      "project": "PB-2026-02",
      "material": "M-008",
      "quantity": 70,
      "priceCents": 659600,
      "amountCents": 46172000,
      "date": "2026-06-08",
      "plannedDate": "2026-07-18",
      "pbs": "PBS-2-2",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-009",
      "no": "PO26-31",
      "reqId": "PR-L-009",
      "contract": "CT26-31",
      "project": "PB-2026-03",
      "material": "M-001",
      "quantity": 70,
      "priceCents": 127500,
      "amountCents": 8925000,
      "date": "2026-07-08",
      "plannedDate": "2026-08-18",
      "pbs": "PBS-3-3",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-010",
      "no": "PO26-31",
      "reqId": "PR-L-010",
      "contract": "CT26-31",
      "project": "PB-2026-03",
      "material": "M-002",
      "quantity": 85,
      "priceCents": 1782000,
      "amountCents": 151470000,
      "date": "2026-07-08",
      "plannedDate": "2026-08-18",
      "pbs": "PBS-3-1",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-011",
      "no": "PO26-32",
      "reqId": "PR-L-011",
      "contract": "CT26-32",
      "project": "PB-2026-03",
      "material": "M-003",
      "quantity": 85,
      "priceCents": 9152,
      "amountCents": 777920,
      "date": "2026-08-08",
      "plannedDate": "2026-09-18",
      "pbs": "PBS-3-2",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-012",
      "no": "PO26-32",
      "reqId": "PR-L-012",
      "contract": "CT26-32",
      "project": "PB-2026-03",
      "material": "M-004",
      "quantity": 85,
      "priceCents": 360000,
      "amountCents": 30600000,
      "date": "2026-08-08",
      "plannedDate": "2026-09-18",
      "pbs": "PBS-3-3",
      "purchasePath": "order"
    },
    {
      "id": "PO-L-013",
      "no": "PO26-33",
      "reqId": "PR-L-013",
      "contract": "CT26-33",
      "project": "PB-2026-03",
      "material": "M-005",
      "quantity": 0,
      "priceCents": 93100,
      "amountCents": 0,
      "date": "2026-09-08",
      "plannedDate": "2026-10-18",
      "pbs": "PBS-3-1",
      "purchasePath": "order"
    }
  ],
  "receipts": [
    {
      "id": "IN-L-001-1",
      "no": "IN26-001-1",
      "orderId": "PO-L-001",
      "project": "PB-2026-01",
      "material": "M-001",
      "quantity": 13,
      "priceCents": 121250,
      "amountCents": 1576250,
      "date": "2026-04-24",
      "plannedDate": "2026-04-18",
      "pbs": "PBS-1-1",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-001-2",
      "no": "IN26-001-2",
      "orderId": "PO-L-001",
      "project": "PB-2026-01",
      "material": "M-001",
      "quantity": 10,
      "priceCents": 120038,
      "amountCents": 1200380,
      "date": "2026-05-24",
      "plannedDate": "2026-04-18",
      "pbs": "PBS-1-1",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-002-1",
      "no": "IN26-002-1",
      "orderId": "PO-L-002",
      "project": "PB-2026-01",
      "material": "M-001",
      "quantity": 11,
      "priceCents": 127500,
      "amountCents": 1402500,
      "date": "2026-04-16",
      "plannedDate": "2026-04-18",
      "pbs": "PBS-1-2",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-002-2",
      "no": "IN26-002-2",
      "orderId": "PO-L-002",
      "project": "PB-2026-01",
      "material": "M-001",
      "quantity": 8,
      "priceCents": 127500,
      "amountCents": 1020000,
      "date": "2026-05-24",
      "plannedDate": "2026-04-18",
      "pbs": "PBS-1-2",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-003-1",
      "no": "IN26-003-1",
      "orderId": "PO-L-003",
      "project": "PB-2026-01",
      "material": "M-003",
      "quantity": 13,
      "priceCents": 8712,
      "amountCents": 113256,
      "date": "2026-05-16",
      "plannedDate": "2026-05-18",
      "pbs": "PBS-1-3",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-003-2",
      "no": "IN26-003-2",
      "orderId": "PO-L-003",
      "project": "PB-2026-01",
      "material": "M-003",
      "quantity": 10,
      "priceCents": 8886,
      "amountCents": 88860,
      "date": "2026-06-24",
      "plannedDate": "2026-05-18",
      "pbs": "PBS-1-3",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-004-1",
      "no": "IN26-004-1",
      "orderId": "PO-L-004",
      "project": "PB-2026-01",
      "material": "M-004",
      "quantity": 18,
      "priceCents": 374400,
      "amountCents": 6739200,
      "date": "2026-05-24",
      "plannedDate": "2026-05-18",
      "pbs": "PBS-1-1",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-004-2",
      "no": "IN26-004-2",
      "orderId": "PO-L-004",
      "project": "PB-2026-01",
      "material": "M-004",
      "quantity": 13,
      "priceCents": 370656,
      "amountCents": 4818528,
      "date": "2026-06-24",
      "plannedDate": "2026-05-18",
      "pbs": "PBS-1-1",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-005-1",
      "no": "IN26-005-1",
      "orderId": "PO-L-005",
      "project": "PB-2026-02",
      "material": "M-005",
      "quantity": 18,
      "priceCents": 95000,
      "amountCents": 1710000,
      "date": "2026-06-16",
      "plannedDate": "2026-06-18",
      "pbs": "PBS-2-2",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-005-2",
      "no": "IN26-005-2",
      "orderId": "PO-L-005",
      "project": "PB-2026-02",
      "material": "M-005",
      "quantity": 13,
      "priceCents": 95000,
      "amountCents": 1235000,
      "date": "2026-07-24",
      "plannedDate": "2026-06-18",
      "pbs": "PBS-2-2",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-006-1",
      "no": "IN26-006-1",
      "orderId": "PO-L-006",
      "project": "PB-2026-02",
      "material": "M-006",
      "quantity": 18,
      "priceCents": 274400,
      "amountCents": 4939200,
      "date": "2026-06-16",
      "plannedDate": "2026-06-18",
      "pbs": "PBS-2-3",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-006-2",
      "no": "IN26-006-2",
      "orderId": "PO-L-006",
      "project": "PB-2026-02",
      "material": "M-006",
      "quantity": 13,
      "priceCents": 279888,
      "amountCents": 3638544,
      "date": "2026-07-24",
      "plannedDate": null,
      "pbs": "PBS-2-3",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-007-1",
      "no": "IN26-007-1",
      "orderId": "PO-L-007",
      "project": "PB-2026-02",
      "material": "M-007",
      "quantity": 23,
      "priceCents": 12625,
      "amountCents": 290375,
      "date": "2026-07-24",
      "plannedDate": "2026-07-18",
      "pbs": "PBS-2-1",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-007-2",
      "no": "IN26-007-2",
      "orderId": "PO-L-007",
      "project": "PB-2026-02",
      "material": "M-007",
      "quantity": 17,
      "priceCents": 12499,
      "amountCents": 212483,
      "date": "2026-08-24",
      "plannedDate": "2026-07-18",
      "pbs": "PBS-2-1",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-008-1",
      "no": "IN26-008-1",
      "orderId": "PO-L-008",
      "project": "PB-2026-02",
      "material": "M-008",
      "quantity": 23,
      "priceCents": 659600,
      "amountCents": 15170800,
      "date": "2026-07-16",
      "plannedDate": "2026-07-18",
      "pbs": "PBS-2-2",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-008-2",
      "no": "IN26-008-2",
      "orderId": "PO-L-008",
      "project": "PB-2026-02",
      "material": "M-008",
      "quantity": 17,
      "priceCents": 659600,
      "amountCents": 11213200,
      "date": "2026-08-24",
      "plannedDate": "2026-07-18",
      "pbs": "PBS-2-2",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-009-1",
      "no": "IN26-009-1",
      "orderId": "PO-L-009",
      "project": "PB-2026-03",
      "material": "M-001",
      "quantity": 23,
      "priceCents": 127500,
      "amountCents": 2932500,
      "date": "2026-08-16",
      "plannedDate": "2026-08-18",
      "pbs": "PBS-3-3",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-009-2",
      "no": "IN26-009-2",
      "orderId": "PO-L-009",
      "project": "PB-2026-03",
      "material": "M-001",
      "quantity": 17,
      "priceCents": 130050,
      "amountCents": 2210850,
      "date": "2026-09-24",
      "plannedDate": "2026-08-18",
      "pbs": "PBS-3-3",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-010-1",
      "no": "IN26-010-1",
      "orderId": "PO-L-010",
      "project": "PB-2026-03",
      "material": "M-002",
      "quantity": 28,
      "priceCents": 1782000,
      "amountCents": 49896000,
      "date": "2026-08-24",
      "plannedDate": "2026-08-18",
      "pbs": "PBS-3-1",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-010-2",
      "no": "IN26-010-2",
      "orderId": "PO-L-010",
      "project": "PB-2026-03",
      "material": "M-002",
      "quantity": 21,
      "priceCents": 1764180,
      "amountCents": 37047780,
      "date": "2026-09-24",
      "plannedDate": "2026-08-18",
      "pbs": "PBS-3-1",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-011-1",
      "no": "IN26-011-1",
      "orderId": "PO-L-011",
      "project": "PB-2026-03",
      "material": "M-003",
      "quantity": 28,
      "priceCents": 9152,
      "amountCents": 256256,
      "date": "2026-09-16",
      "plannedDate": "2026-09-18",
      "pbs": "PBS-3-2",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-011-2",
      "no": "IN26-011-2",
      "orderId": "PO-L-011",
      "project": "PB-2026-03",
      "material": "M-003",
      "quantity": 21,
      "priceCents": 9152,
      "amountCents": 192192,
      "date": "2026-10-24",
      "plannedDate": "2026-09-18",
      "pbs": "PBS-3-2",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-012-1",
      "no": "IN26-012-1",
      "orderId": "PO-L-012",
      "project": "PB-2026-03",
      "material": "M-004",
      "quantity": 28,
      "priceCents": 360000,
      "amountCents": 10080000,
      "date": "2026-09-16",
      "plannedDate": "2026-09-18",
      "pbs": "PBS-3-3",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-012-2",
      "no": "IN26-012-2",
      "orderId": "PO-L-012",
      "project": "PB-2026-03",
      "material": "M-004",
      "quantity": 21,
      "priceCents": 367200,
      "amountCents": 7711200,
      "date": "2026-10-24",
      "plannedDate": "2026-09-18",
      "pbs": "PBS-3-3",
      "purchasePath": "order"
    },
    {
      "id": "IN-L-DIRECT-01",
      "no": "IN26-DIRECT-01",
      "orderId": null,
      "contractId": "CT26-DIRECT-01",
      "reqId": "PR-L-DIRECT-01",
      "project": "PB-2026-02",
      "material": "M-006",
      "quantity": 12,
      "priceCents": 280000,
      "amountCents": 3360000,
      "date": "2026-09-18",
      "plannedDate": "2026-09-16",
      "pbs": "PBS-2-2",
      "purchasePath": "contract-only"
    }
  ],
  "issues": [
    {
      "id": "OUT-L-001",
      "no": "OUT26-001",
      "receiptId": "IN-L-001-1",
      "project": "PB-2026-01",
      "material": "M-001",
      "quantity": 6,
      "priceCents": 121250,
      "amountCents": 727500,
      "date": "2026-05-25",
      "pbs": "PBS-1-1",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-002",
      "no": "OUT26-002",
      "receiptId": "IN-L-002-1",
      "project": "PB-2026-01",
      "material": "M-001",
      "quantity": 5,
      "priceCents": 127500,
      "amountCents": 637500,
      "date": "2026-05-25",
      "pbs": "PBS-1-2",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-003",
      "no": "OUT26-003",
      "receiptId": "IN-L-003-1",
      "project": "PB-2026-01",
      "material": "M-003",
      "quantity": 6,
      "priceCents": 8712,
      "amountCents": 52272,
      "date": "2026-06-25",
      "pbs": "PBS-1-3",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-004",
      "no": "OUT26-004",
      "receiptId": "IN-L-004-1",
      "project": "PB-2026-01",
      "material": "M-004",
      "quantity": 9,
      "priceCents": 374400,
      "amountCents": 3369600,
      "date": "2026-06-25",
      "pbs": "PBS-1-1",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-005",
      "no": "OUT26-005",
      "receiptId": "IN-L-005-1",
      "project": "PB-2026-02",
      "material": "M-005",
      "quantity": 9,
      "priceCents": 95000,
      "amountCents": 855000,
      "date": "2026-07-25",
      "pbs": "PBS-2-2",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-006",
      "no": "OUT26-006",
      "receiptId": "IN-L-006-1",
      "project": "PB-2026-02",
      "material": "M-006",
      "quantity": 9,
      "priceCents": 274400,
      "amountCents": 2469600,
      "date": "2026-07-25",
      "pbs": "PBS-2-3",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-007",
      "no": "OUT26-007",
      "receiptId": "IN-L-007-1",
      "project": "PB-2026-02",
      "material": "M-007",
      "quantity": 11,
      "priceCents": 12625,
      "amountCents": 138875,
      "date": "2026-08-25",
      "pbs": "PBS-2-1",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-008",
      "no": "OUT26-008",
      "receiptId": "IN-L-008-1",
      "project": "PB-2026-02",
      "material": "M-008",
      "quantity": 11,
      "priceCents": 659600,
      "amountCents": 7255600,
      "date": "2026-08-25",
      "pbs": "PBS-2-2",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-009",
      "no": "OUT26-009",
      "receiptId": "IN-L-009-1",
      "project": "PB-2026-03",
      "material": "M-001",
      "quantity": 11,
      "priceCents": 127500,
      "amountCents": 1402500,
      "date": "2026-09-25",
      "pbs": "PBS-3-3",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-010",
      "no": "OUT26-010",
      "receiptId": "IN-L-010-1",
      "project": "PB-2026-03",
      "material": "M-002",
      "quantity": 14,
      "priceCents": 1782000,
      "amountCents": 24948000,
      "date": "2026-09-25",
      "pbs": "PBS-3-1",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-011",
      "no": "OUT26-011",
      "receiptId": "IN-L-011-1",
      "project": "PB-2026-03",
      "material": "M-003",
      "quantity": 14,
      "priceCents": 9152,
      "amountCents": 128128,
      "date": "2026-10-25",
      "pbs": "PBS-3-2",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-012",
      "no": "OUT26-012",
      "receiptId": "IN-L-012-1",
      "project": "PB-2026-03",
      "material": "M-004",
      "quantity": 14,
      "priceCents": 360000,
      "amountCents": 5040000,
      "date": "2026-10-25",
      "pbs": "PBS-3-3",
      "purchasePath": "order"
    },
    {
      "id": "OUT-L-DIRECT-01",
      "no": "OUT26-DIRECT-01",
      "receiptId": "IN-L-DIRECT-01",
      "project": "PB-2026-02",
      "material": "M-006",
      "quantity": 6,
      "priceCents": 280000,
      "amountCents": 1680000,
      "date": "2026-10-05",
      "pbs": "PBS-2-2",
      "purchasePath": "contract-only"
    }
  ],
  "contracts": [
    {
      "id": "CT26-11",
      "no": "CT26-11",
      "project": "PB-2026-01",
      "date": "2026-02-20",
      "materialIds": [
        "M-001",
        "M-001"
      ],
      "purchasePath": "order"
    },
    {
      "id": "CT26-12",
      "no": "CT26-12",
      "project": "PB-2026-01",
      "date": "2026-03-20",
      "materialIds": [
        "M-003",
        "M-004"
      ],
      "purchasePath": "order"
    },
    {
      "id": "CT26-21",
      "no": "CT26-21",
      "project": "PB-2026-02",
      "date": "2026-04-20",
      "materialIds": [
        "M-005",
        "M-006"
      ],
      "purchasePath": "order"
    },
    {
      "id": "CT26-22",
      "no": "CT26-22",
      "project": "PB-2026-02",
      "date": "2026-05-20",
      "materialIds": [
        "M-007",
        "M-008"
      ],
      "purchasePath": "order"
    },
    {
      "id": "CT26-31",
      "no": "CT26-31",
      "project": "PB-2026-03",
      "date": "2026-06-20",
      "materialIds": [
        "M-001",
        "M-002"
      ],
      "purchasePath": "order"
    },
    {
      "id": "CT26-32",
      "no": "CT26-32",
      "project": "PB-2026-03",
      "date": "2026-07-20",
      "materialIds": [
        "M-003",
        "M-004"
      ],
      "purchasePath": "order"
    },
    {
      "id": "CT26-33",
      "no": "CT26-33",
      "project": "PB-2026-03",
      "date": "2026-08-20",
      "materialIds": [
        "M-005"
      ],
      "purchasePath": "order"
    },
    {
      "id": "CT26-DIRECT-01",
      "no": "CT26-DIRECT-01",
      "project": "PB-2026-02",
      "date": "2026-08-10",
      "materialIds": [
        "M-006"
      ],
      "purchasePath": "contract-only",
      "reqId": "PR-L-DIRECT-01"
    }
  ],
  "metrics": [
    {
      "id": "L1-02",
      "name": "请购金额",
      "components": "C01、C03",
      "chart": "数字卡；按项目预算分组条形图",
      "display": "请购金额卡与项目对比；点击项目条形可联动筛选。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；稳定行标识、单头 / 行金额、状态与币税口径",
      "category": "base"
    },
    {
      "id": "L1-04",
      "name": "订单金额",
      "components": "C01、C03",
      "chart": "数字卡；分组条形图",
      "display": "订单金额卡；与请购、入库、领用并列比较，不作为漏斗。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；T-01、T-04、T-06；重复展开不重复计订单",
      "category": "base"
    },
    {
      "id": "L1-06",
      "name": "入库金额",
      "components": "C01、C03",
      "chart": "数字卡；分组条形图",
      "display": "有效净入库金额；同时作为金额入库率分子。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；逐批识别；退货、冲销与币税口径确认",
      "category": "base"
    },
    {
      "id": "L1-07",
      "name": "领用金额",
      "components": "C01、C03",
      "chart": "数字卡；分组条形图",
      "display": "有效净领用金额；不称为实付金额或实际消耗成本。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；材料出库确认口径；退库规则确认",
      "category": "base"
    },
    {
      "id": "L1-08",
      "name": "各环节单据数",
      "components": "C02、C08",
      "chart": "单据计数卡；分环节明细表",
      "display": "请购、订单、入库、出库分别计数；合同稳定标识未确认，单据数显示待确认，保留候选明细。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；按单据稳定 ID 计数，不按行数计单据",
      "category": "base"
    },
    {
      "id": "L1-09",
      "name": "物料种类数",
      "components": "C02、C08",
      "chart": "数字卡；物料筛选与明细",
      "display": "非空物料编码去重数；按预算、物料和截至日联动。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；编码唯一范围；空编码单列缺失",
      "category": "base"
    },
    {
      "id": "L1-12",
      "name": "PBS 节点数",
      "components": "C02、C09",
      "chart": "节点数字卡；PBS 树形列表",
      "display": "节点总数及末级数；查看 Code / Name / Fcode；按项目预算范围展示完整树。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；正式四字段树完整、唯一；仅跟随预算筛选，不随物料 / 月截断树",
      "category": "base"
    },
    {
      "id": "L2-10",
      "name": "订单入库率",
      "components": "C05",
      "chart": "金额环形进度；同物料数量进度条",
      "display": "金额入库率用汇总金额相除；数量入库率选择单物料后计算。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；同截至日、可比单位；零分母显示“—”；只纳入已对应到所选订单的入库，排除无订单关联的合同候选路径。",
      "category": "linked"
    },
    {
      "id": "L2-11",
      "name": "下单完成率",
      "components": "C05",
      "chart": "同物料水平进度条",
      "display": "请购转下单数量比例；选择物料，不混加件、套、米。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；行级对应与分配量确认；累计截至口径",
      "category": "linked"
    },
    {
      "id": "L2-15",
      "name": "采购价差",
      "components": "C07、C08",
      "chart": "正负条形图；逐行价差表",
      "display": "请购→订单逐行价差率；查看原单价、订单单价及价差金额。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；同物料、单位、币种及税口径；不平均行级百分比",
      "category": "linked"
    },
    {
      "id": "L2-16",
      "name": "入库价差",
      "components": "C07、C08",
      "chart": "正负条形图；批次价差表",
      "display": "订单→入库逐批价差率；支持切换对比环节。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；按实际订单行关联批次；不合并为未经确认的平均价差",
      "category": "linked"
    },
    {
      "id": "L3-01",
      "name": "入库及时率",
      "components": "C06",
      "chart": "及时率环形图；分子 / 分母标注",
      "display": "按日期齐全的有效入库批次行计算；缺日期批次另列。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；分批分别判断；到货日期不能替代入库日期",
      "category": "linked"
    },
    {
      "id": "L3-02",
      "name": "入库延期天数",
      "components": "C06",
      "chart": "平均 / 最大天数数字卡",
      "display": "只统计已入库且延期批次；无延期样本显示“—”，不伪造 0 天平均。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；与 L3-01 相同粒度、日期与范围",
      "category": "linked"
    },
    {
      "id": "L3-08",
      "name": "月度入库趋势",
      "components": "C04",
      "chart": "双序列折线图；金额 / 单据数切换",
      "display": "按实际入库月份汇总；单据数按月去重。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；退货月份归属、历史覆盖与日期规则",
      "category": "base"
    },
    {
      "id": "L3-09",
      "name": "月度领用趋势",
      "components": "C04",
      "chart": "双序列折线图；金额 / 单据数切换",
      "display": "与入库趋势并列展示领用趋势；点击月份切换截至日。",
      "condition": "基础标识、状态、币税、版本及覆盖范围均须实际补齐、验证；材料出库日期与退库归属确认",
      "category": "base"
    }
  ],
  "interfaceRequirements": [
    {
      "name": "HTTP 方法与鉴权",
      "requirement": "用友逐接口交付方法、地址、参数位置、鉴权签名、租户账套及错误码，附完整可调用样例。"
    },
    {
      "name": "全量查询",
      "requirement": "实现授权组织 / 账套及历史范围查询，定义稳定主键、截止上界或快照、分批规则，并提供 ERP 数量及金额对账。"
    },
    {
      "name": "分页",
      "requirement": "实现页码或游标、起始页、页大小、结束条件、稳定排序及一致性窗口，提供首中尾越界与失败样例。"
    },
    {
      "name": "增量查询",
      "requirement": "实现修改时间或变更序号、边界精度和时区，覆盖新增、修改、删除、作废、反审核及迟到变更，提供连续增量对账。"
    }
  ],
  "assumptions": {
    "mockOnly": true,
    "contractIdentityConfirmed": false,
    "relationsExplicitlyProvided": true,
    "historyMode": "fixed-example-business-date-filter",
    "contractOnlyPath": "候选测试路径，实际规则待用友确认"
  }
};
