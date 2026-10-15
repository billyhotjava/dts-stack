// 由 build_dashboard_data.py 生成，请勿手改。
window.DASH_DATA = {
 "meta": {
  "generated_from": [
   "v4/pjm/test/ods_*_v2.csv",
   "202610/test/ods_eqp_*.csv"
  ],
  "as_of": "2026-10-14",
  "note": "测试数据原型；口径按 v4/pjm/metric-handbook.md 的公式在 build_dashboard_data.py 中实现。"
 },
 "summary": {
  "as_of": "2026-10-14",
  "project_total": 10,
  "project_active": 10,
  "project_delayed": 10,
  "project_watch": 0,
  "dept_total": 10,
  "composite_health": 42.2,
  "health_parts": [
   {
    "name": "进度",
    "score": 43.1,
    "weight": 40
   },
   {
    "name": "质量",
    "score": 36.0,
    "weight": 30
   },
   {
    "name": "技术状态",
    "score": 47.2,
    "weight": 30
   }
  ],
  "warning_index": 80,
  "project_status_mix": [
   {
    "name": "进行中",
    "value": 0
   },
   {
    "name": "关注",
    "value": 0
   },
   {
    "name": "延期",
    "value": 10
   },
   {
    "name": "完成",
    "value": 0
   }
  ],
  "projects": [
   {
    "project_no": "XM-2026-C01",
    "subsystem": "总体分系统",
    "dept": "总体室",
    "manager": "孙PM",
    "owner": "王工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-01-06",
    "plan_end": "2026-08-26",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C02",
    "subsystem": "控制分系统",
    "dept": "控制室",
    "manager": "陈PM",
    "owner": "陈工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-02-06",
    "plan_end": "2026-09-26",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C03",
    "subsystem": "动力分系统",
    "dept": "动力室",
    "manager": "赵PM",
    "owner": "赵工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-03-06",
    "plan_end": "2026-10-24",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C04",
    "subsystem": "制导分系统",
    "dept": "制导室",
    "manager": "林PM",
    "owner": "林工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-04-06",
    "plan_end": "2026-11-24",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C05",
    "subsystem": "软件分系统",
    "dept": "软件室",
    "manager": "沈PM",
    "owner": "沈工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-05-06",
    "plan_end": "2026-12-24",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C06",
    "subsystem": "结构分系统",
    "dept": "结构室",
    "manager": "周PM",
    "owner": "周工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-06-06",
    "plan_end": "2027-01-24",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C07",
    "subsystem": "电源分系统",
    "dept": "电源室",
    "manager": "宋PM",
    "owner": "宋工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-07-06",
    "plan_end": "2027-02-23",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C08",
    "subsystem": "电子分系统",
    "dept": "电子室",
    "manager": "徐PM",
    "owner": "徐工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-08-06",
    "plan_end": "2027-03-26",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C09",
    "subsystem": "测控分系统",
    "dept": "测控室",
    "manager": "田PM",
    "owner": "田工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-09-06",
    "plan_end": "2027-04-26",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C10",
    "subsystem": "试验分系统",
    "dept": "试验室",
    "manager": "柳PM",
    "owner": "柳工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-10-06",
    "plan_end": "2027-05-26",
    "progress": 40.0,
    "status": "延期"
   }
  ]
 },
 "progress": {
  "total_nodes": 50,
  "due_nodes": 27,
  "completed": 20,
  "incomplete": 30,
  "groups": {
   "on_time": 10,
   "overdue_done": 10,
   "pending": 10,
   "overdue_open": 10,
   "abnormal": 10
  },
  "group_labels": {
   "on_time": "按时完成",
   "overdue_done": "超期完成",
   "pending": "正常待完成",
   "overdue_open": "超期未完成",
   "abnormal": "不正常待变更"
  },
  "completion_rate": 40.0,
  "on_time_rate": 37.0,
  "overdue_rate": 37.0,
  "overdue_completion_rate": 50.0,
  "abnormal_rate": 55.6,
  "milestone_total": 20,
  "milestone_done": 10,
  "milestone_completion_rate": 50.0,
  "milestone_on_time_rate": 50.0,
  "high_risk_incomplete": 20,
  "health": 43.1,
  "warning_index": 80,
  "node_type_mix": [
   {
    "name": "里程碑",
    "value": 20
   },
   {
    "name": "重大节点",
    "value": 10
   },
   {
    "name": "重要节点",
    "value": 20
   }
  ],
  "monthly": [
   {
    "month": "2026-02",
    "planned": 1,
    "completed": 1,
    "on_time": 1,
    "overdue_done": 0,
    "overdue_open": 0,
    "abnormal": 0
   },
   {
    "month": "2026-03",
    "planned": 2,
    "completed": 1,
    "on_time": 1,
    "overdue_done": 1,
    "overdue_open": 0,
    "abnormal": 0
   },
   {
    "month": "2026-04",
    "planned": 2,
    "completed": 2,
    "on_time": 1,
    "overdue_done": 1,
    "overdue_open": 0,
    "abnormal": 0
   },
   {
    "month": "2026-05",
    "planned": 3,
    "completed": 2,
    "on_time": 1,
    "overdue_done": 1,
    "overdue_open": 0,
    "abnormal": 0
   },
   {
    "month": "2026-06",
    "planned": 3,
    "completed": 2,
    "on_time": 1,
    "overdue_done": 1,
    "overdue_open": 0,
    "abnormal": 0
   },
   {
    "month": "2026-07",
    "planned": 4,
    "completed": 2,
    "on_time": 1,
    "overdue_done": 1,
    "overdue_open": 1,
    "abnormal": 0
   },
   {
    "month": "2026-08",
    "planned": 5,
    "completed": 2,
    "on_time": 1,
    "overdue_done": 1,
    "overdue_open": 1,
    "abnormal": 1
   },
   {
    "month": "2026-09",
    "planned": 5,
    "completed": 2,
    "on_time": 1,
    "overdue_done": 1,
    "overdue_open": 1,
    "abnormal": 1
   },
   {
    "month": "2026-10",
    "planned": 5,
    "completed": 2,
    "on_time": 1,
    "overdue_done": 1,
    "overdue_open": 1,
    "abnormal": 1
   },
   {
    "month": "2026-11",
    "planned": 5,
    "completed": 2,
    "on_time": 1,
    "overdue_done": 1,
    "overdue_open": 1,
    "abnormal": 1
   },
   {
    "month": "2026-12",
    "planned": 4,
    "completed": 1,
    "on_time": 0,
    "overdue_done": 1,
    "overdue_open": 1,
    "abnormal": 1
   },
   {
    "month": "2027-01",
    "planned": 3,
    "completed": 1,
    "on_time": 0,
    "overdue_done": 0,
    "overdue_open": 1,
    "abnormal": 1
   },
   {
    "month": "2027-02",
    "planned": 3,
    "completed": 0,
    "on_time": 0,
    "overdue_done": 0,
    "overdue_open": 1,
    "abnormal": 1
   },
   {
    "month": "2027-03",
    "planned": 2,
    "completed": 0,
    "on_time": 0,
    "overdue_done": 0,
    "overdue_open": 1,
    "abnormal": 1
   },
   {
    "month": "2027-04",
    "planned": 2,
    "completed": 0,
    "on_time": 0,
    "overdue_done": 0,
    "overdue_open": 1,
    "abnormal": 1
   },
   {
    "month": "2027-05",
    "planned": 1,
    "completed": 0,
    "on_time": 0,
    "overdue_done": 0,
    "overdue_open": 0,
    "abnormal": 1
   }
  ],
  "by_project": [
   {
    "project_no": "XM-2026-C01",
    "subsystem": "总体分系统",
    "dept": "总体室",
    "manager": "孙PM",
    "owner": "王工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-01-06",
    "plan_end": "2026-08-26",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C02",
    "subsystem": "控制分系统",
    "dept": "控制室",
    "manager": "陈PM",
    "owner": "陈工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-02-06",
    "plan_end": "2026-09-26",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C03",
    "subsystem": "动力分系统",
    "dept": "动力室",
    "manager": "赵PM",
    "owner": "赵工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-03-06",
    "plan_end": "2026-10-24",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C04",
    "subsystem": "制导分系统",
    "dept": "制导室",
    "manager": "林PM",
    "owner": "林工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-04-06",
    "plan_end": "2026-11-24",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C05",
    "subsystem": "软件分系统",
    "dept": "软件室",
    "manager": "沈PM",
    "owner": "沈工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-05-06",
    "plan_end": "2026-12-24",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C06",
    "subsystem": "结构分系统",
    "dept": "结构室",
    "manager": "周PM",
    "owner": "周工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-06-06",
    "plan_end": "2027-01-24",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C07",
    "subsystem": "电源分系统",
    "dept": "电源室",
    "manager": "宋PM",
    "owner": "宋工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-07-06",
    "plan_end": "2027-02-23",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C08",
    "subsystem": "电子分系统",
    "dept": "电子室",
    "manager": "徐PM",
    "owner": "徐工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-08-06",
    "plan_end": "2027-03-26",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C09",
    "subsystem": "测控分系统",
    "dept": "测控室",
    "manager": "田PM",
    "owner": "田工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-09-06",
    "plan_end": "2027-04-26",
    "progress": 40.0,
    "status": "延期"
   },
   {
    "project_no": "XM-2026-C10",
    "subsystem": "试验分系统",
    "dept": "试验室",
    "manager": "柳PM",
    "owner": "柳工",
    "nodes": 5,
    "done": 2,
    "overdue_open": 1,
    "abnormal": 1,
    "high_risk": 2,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    },
    "plan_start": "2026-10-06",
    "plan_end": "2027-05-26",
    "progress": 40.0,
    "status": "延期"
   }
  ],
  "by_dept": [
   {
    "dept": "总体室",
    "nodes": 5,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    }
   },
   {
    "dept": "控制室",
    "nodes": 5,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    }
   },
   {
    "dept": "动力室",
    "nodes": 5,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    }
   },
   {
    "dept": "制导室",
    "nodes": 5,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    }
   },
   {
    "dept": "软件室",
    "nodes": 5,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    }
   },
   {
    "dept": "结构室",
    "nodes": 5,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    }
   },
   {
    "dept": "电源室",
    "nodes": 5,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    }
   },
   {
    "dept": "电子室",
    "nodes": 5,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    }
   },
   {
    "dept": "测控室",
    "nodes": 5,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    }
   },
   {
    "dept": "试验室",
    "nodes": 5,
    "groups": {
     "on_time": 1,
     "overdue_done": 1,
     "pending": 1,
     "overdue_open": 1,
     "abnormal": 1
    }
   }
  ],
  "delay_top": [
   {
    "project_no": "XM-2026-C04",
    "subsystem": "制导分系统",
    "task": "惯导制导系统联调准备",
    "node_type": "重要节点",
    "dept": "制导室",
    "owner": "林工",
    "plan_date": "2026-10-05",
    "delay_days": 15,
    "risk_level": "高",
    "reason": "接口边界调整后重新排产",
    "expected": "2026-11-17"
   },
   {
    "project_no": "XM-2026-C08",
    "subsystem": "电子分系统",
    "task": "电子载荷组件联调准备",
    "node_type": "重要节点",
    "dept": "电子室",
    "owner": "徐工",
    "plan_date": "2027-02-04",
    "delay_days": 15,
    "risk_level": "高",
    "reason": "接口边界调整后重新排产",
    "expected": "2027-03-19"
   },
   {
    "project_no": "XM-2026-C02",
    "subsystem": "控制分系统",
    "task": "飞控执行机构联调准备",
    "node_type": "重要节点",
    "dept": "控制室",
    "owner": "陈工",
    "plan_date": "2026-08-07",
    "delay_days": 13,
    "risk_level": "高",
    "reason": "接口边界调整后重新排产",
    "expected": "2026-09-17"
   },
   {
    "project_no": "XM-2026-C06",
    "subsystem": "结构分系统",
    "task": "复合结构组件联调准备",
    "node_type": "重要节点",
    "dept": "结构室",
    "owner": "周工",
    "plan_date": "2026-12-05",
    "delay_days": 13,
    "risk_level": "高",
    "reason": "接口边界调整后重新排产",
    "expected": "2027-01-15"
   },
   {
    "project_no": "XM-2026-C10",
    "subsystem": "试验分系统",
    "task": "环境试验保障平台联调准备",
    "node_type": "重要节点",
    "dept": "试验室",
    "owner": "柳工",
    "plan_date": "2027-04-06",
    "delay_days": 13,
    "risk_level": "高",
    "reason": "接口边界调整后重新排产",
    "expected": "2027-05-17"
   },
   {
    "project_no": "XM-2026-C03",
    "subsystem": "动力分系统",
    "task": "姿轨动力系统联调准备",
    "node_type": "重要节点",
    "dept": "动力室",
    "owner": "赵工",
    "plan_date": "2026-09-04",
    "delay_days": 12,
    "risk_level": "高",
    "reason": "关键件到货晚于计划",
    "expected": "2026-10-07"
   },
   {
    "project_no": "XM-2026-C07",
    "subsystem": "电源分系统",
    "task": "高可靠电源系统联调准备",
    "node_type": "重要节点",
    "dept": "电源室",
    "owner": "宋工",
    "plan_date": "2027-01-04",
    "delay_days": 12,
    "risk_level": "高",
    "reason": "关键件到货晚于计划",
    "expected": "2027-02-06"
   },
   {
    "project_no": "XM-2026-C01",
    "subsystem": "总体分系统",
    "task": "综合统筹平台联调准备",
    "node_type": "重要节点",
    "dept": "总体室",
    "owner": "王工",
    "plan_date": "2026-07-07",
    "delay_days": 10,
    "risk_level": "高",
    "reason": "关键件到货晚于计划",
    "expected": "2026-08-07"
   },
   {
    "project_no": "XM-2026-C05",
    "subsystem": "软件分系统",
    "task": "实时软件平台联调准备",
    "node_type": "重要节点",
    "dept": "软件室",
    "owner": "沈工",
    "plan_date": "2026-11-04",
    "delay_days": 10,
    "risk_level": "高",
    "reason": "关键件到货晚于计划",
    "expected": "2026-12-05"
   },
   {
    "project_no": "XM-2026-C09",
    "subsystem": "测控分系统",
    "task": "测控链路系统联调准备",
    "node_type": "重要节点",
    "dept": "测控室",
    "owner": "田工",
    "plan_date": "2027-03-07",
    "delay_days": 10,
    "risk_level": "高",
    "reason": "关键件到货晚于计划",
    "expected": "2027-04-07"
   }
  ],
  "gantt": [
   {
    "project_no": "XM-2026-C01",
    "subsystem": "总体分系统",
    "dept": "总体室",
    "status": "延期",
    "segments": [
     {
      "task": "综合统筹平台需求基线评审",
      "type": "里程碑",
      "group": "on_time",
      "plan_start": "2026-01-06",
      "plan_end": "2026-02-07",
      "actual_start": "2026-01-06",
      "actual_end": "2026-02-06",
      "delay_days": 0,
      "risk_level": ""
     },
     {
      "task": "综合统筹平台详细设计评审",
      "type": "重要节点",
      "group": "overdue_done",
      "plan_start": "2026-02-24",
      "plan_end": "2026-03-29",
      "actual_start": "2026-02-24",
      "actual_end": "2026-04-03",
      "delay_days": 5,
      "risk_level": "中"
     },
     {
      "task": "综合统筹平台关键件交付",
      "type": "重大节点",
      "group": "pending",
      "plan_start": "2026-04-14",
      "plan_end": "2026-05-18",
      "actual_start": null,
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "中"
     },
     {
      "task": "综合统筹平台联调准备",
      "type": "重要节点",
      "group": "overdue_open",
      "plan_start": "2026-06-02",
      "plan_end": "2026-07-07",
      "actual_start": "2026-06-02",
      "actual_end": null,
      "delay_days": 10,
      "risk_level": "高"
     },
     {
      "task": "综合统筹平台综合联试",
      "type": "里程碑",
      "group": "abnormal",
      "plan_start": "2026-07-21",
      "plan_end": "2026-08-26",
      "actual_start": "2026-07-21",
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "高"
     }
    ]
   },
   {
    "project_no": "XM-2026-C02",
    "subsystem": "控制分系统",
    "dept": "控制室",
    "status": "延期",
    "segments": [
     {
      "task": "飞控执行机构需求基线评审",
      "type": "里程碑",
      "group": "on_time",
      "plan_start": "2026-02-06",
      "plan_end": "2026-03-10",
      "actual_start": "2026-02-06",
      "actual_end": "2026-03-09",
      "delay_days": 0,
      "risk_level": ""
     },
     {
      "task": "飞控执行机构详细设计评审",
      "type": "重要节点",
      "group": "overdue_done",
      "plan_start": "2026-03-27",
      "plan_end": "2026-04-29",
      "actual_start": "2026-03-27",
      "actual_end": "2026-05-06",
      "delay_days": 7,
      "risk_level": "中"
     },
     {
      "task": "飞控执行机构关键件交付",
      "type": "重大节点",
      "group": "pending",
      "plan_start": "2026-05-15",
      "plan_end": "2026-06-18",
      "actual_start": null,
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "中"
     },
     {
      "task": "飞控执行机构联调准备",
      "type": "重要节点",
      "group": "overdue_open",
      "plan_start": "2026-07-03",
      "plan_end": "2026-08-07",
      "actual_start": "2026-07-03",
      "actual_end": null,
      "delay_days": 13,
      "risk_level": "高"
     },
     {
      "task": "飞控执行机构综合联试",
      "type": "里程碑",
      "group": "abnormal",
      "plan_start": "2026-08-21",
      "plan_end": "2026-09-26",
      "actual_start": "2026-08-21",
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "高"
     }
    ]
   },
   {
    "project_no": "XM-2026-C03",
    "subsystem": "动力分系统",
    "dept": "动力室",
    "status": "延期",
    "segments": [
     {
      "task": "姿轨动力系统需求基线评审",
      "type": "里程碑",
      "group": "on_time",
      "plan_start": "2026-03-06",
      "plan_end": "2026-04-07",
      "actual_start": "2026-03-06",
      "actual_end": "2026-04-06",
      "delay_days": 0,
      "risk_level": ""
     },
     {
      "task": "姿轨动力系统详细设计评审",
      "type": "重要节点",
      "group": "overdue_done",
      "plan_start": "2026-04-24",
      "plan_end": "2026-05-27",
      "actual_start": "2026-04-24",
      "actual_end": "2026-06-03",
      "delay_days": 7,
      "risk_level": "中"
     },
     {
      "task": "姿轨动力系统关键件交付",
      "type": "重大节点",
      "group": "pending",
      "plan_start": "2026-06-12",
      "plan_end": "2026-07-16",
      "actual_start": null,
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "中"
     },
     {
      "task": "姿轨动力系统联调准备",
      "type": "重要节点",
      "group": "overdue_open",
      "plan_start": "2026-07-31",
      "plan_end": "2026-09-04",
      "actual_start": "2026-07-31",
      "actual_end": null,
      "delay_days": 12,
      "risk_level": "高"
     },
     {
      "task": "姿轨动力系统综合联试",
      "type": "里程碑",
      "group": "abnormal",
      "plan_start": "2026-09-18",
      "plan_end": "2026-10-24",
      "actual_start": "2026-09-18",
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "高"
     }
    ]
   },
   {
    "project_no": "XM-2026-C04",
    "subsystem": "制导分系统",
    "dept": "制导室",
    "status": "延期",
    "segments": [
     {
      "task": "惯导制导系统需求基线评审",
      "type": "里程碑",
      "group": "on_time",
      "plan_start": "2026-04-06",
      "plan_end": "2026-05-08",
      "actual_start": "2026-04-06",
      "actual_end": "2026-05-07",
      "delay_days": 0,
      "risk_level": ""
     },
     {
      "task": "惯导制导系统详细设计评审",
      "type": "重要节点",
      "group": "overdue_done",
      "plan_start": "2026-05-25",
      "plan_end": "2026-06-27",
      "actual_start": "2026-05-25",
      "actual_end": "2026-07-06",
      "delay_days": 9,
      "risk_level": "中"
     },
     {
      "task": "惯导制导系统关键件交付",
      "type": "重大节点",
      "group": "pending",
      "plan_start": "2026-07-13",
      "plan_end": "2026-08-16",
      "actual_start": null,
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "中"
     },
     {
      "task": "惯导制导系统联调准备",
      "type": "重要节点",
      "group": "overdue_open",
      "plan_start": "2026-08-31",
      "plan_end": "2026-10-05",
      "actual_start": "2026-08-31",
      "actual_end": null,
      "delay_days": 15,
      "risk_level": "高"
     },
     {
      "task": "惯导制导系统综合联试",
      "type": "里程碑",
      "group": "abnormal",
      "plan_start": "2026-10-19",
      "plan_end": "2026-11-24",
      "actual_start": "2026-10-19",
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "高"
     }
    ]
   },
   {
    "project_no": "XM-2026-C05",
    "subsystem": "软件分系统",
    "dept": "软件室",
    "status": "延期",
    "segments": [
     {
      "task": "实时软件平台需求基线评审",
      "type": "里程碑",
      "group": "on_time",
      "plan_start": "2026-05-06",
      "plan_end": "2026-06-07",
      "actual_start": "2026-05-06",
      "actual_end": "2026-06-06",
      "delay_days": 0,
      "risk_level": ""
     },
     {
      "task": "实时软件平台详细设计评审",
      "type": "重要节点",
      "group": "overdue_done",
      "plan_start": "2026-06-24",
      "plan_end": "2026-07-27",
      "actual_start": "2026-06-24",
      "actual_end": "2026-08-02",
      "delay_days": 6,
      "risk_level": "中"
     },
     {
      "task": "实时软件平台关键件交付",
      "type": "重大节点",
      "group": "pending",
      "plan_start": "2026-08-12",
      "plan_end": "2026-09-15",
      "actual_start": null,
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "中"
     },
     {
      "task": "实时软件平台联调准备",
      "type": "重要节点",
      "group": "overdue_open",
      "plan_start": "2026-09-30",
      "plan_end": "2026-11-04",
      "actual_start": "2026-09-30",
      "actual_end": null,
      "delay_days": 10,
      "risk_level": "高"
     },
     {
      "task": "实时软件平台综合联试",
      "type": "里程碑",
      "group": "abnormal",
      "plan_start": "2026-11-18",
      "plan_end": "2026-12-24",
      "actual_start": "2026-11-18",
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "高"
     }
    ]
   },
   {
    "project_no": "XM-2026-C06",
    "subsystem": "结构分系统",
    "dept": "结构室",
    "status": "延期",
    "segments": [
     {
      "task": "复合结构组件需求基线评审",
      "type": "里程碑",
      "group": "on_time",
      "plan_start": "2026-06-06",
      "plan_end": "2026-07-08",
      "actual_start": "2026-06-06",
      "actual_end": "2026-07-07",
      "delay_days": 0,
      "risk_level": ""
     },
     {
      "task": "复合结构组件详细设计评审",
      "type": "重要节点",
      "group": "overdue_done",
      "plan_start": "2026-07-25",
      "plan_end": "2026-08-27",
      "actual_start": "2026-07-25",
      "actual_end": "2026-09-03",
      "delay_days": 7,
      "risk_level": "中"
     },
     {
      "task": "复合结构组件关键件交付",
      "type": "重大节点",
      "group": "pending",
      "plan_start": "2026-09-12",
      "plan_end": "2026-10-16",
      "actual_start": null,
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "中"
     },
     {
      "task": "复合结构组件联调准备",
      "type": "重要节点",
      "group": "overdue_open",
      "plan_start": "2026-10-31",
      "plan_end": "2026-12-05",
      "actual_start": "2026-10-31",
      "actual_end": null,
      "delay_days": 13,
      "risk_level": "高"
     },
     {
      "task": "复合结构组件综合联试",
      "type": "里程碑",
      "group": "abnormal",
      "plan_start": "2026-12-19",
      "plan_end": "2027-01-24",
      "actual_start": "2026-12-19",
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "高"
     }
    ]
   },
   {
    "project_no": "XM-2026-C07",
    "subsystem": "电源分系统",
    "dept": "电源室",
    "status": "延期",
    "segments": [
     {
      "task": "高可靠电源系统需求基线评审",
      "type": "里程碑",
      "group": "on_time",
      "plan_start": "2026-07-06",
      "plan_end": "2026-08-07",
      "actual_start": "2026-07-06",
      "actual_end": "2026-08-06",
      "delay_days": 0,
      "risk_level": ""
     },
     {
      "task": "高可靠电源系统详细设计评审",
      "type": "重要节点",
      "group": "overdue_done",
      "plan_start": "2026-08-24",
      "plan_end": "2026-09-26",
      "actual_start": "2026-08-24",
      "actual_end": "2026-10-01",
      "delay_days": 5,
      "risk_level": "中"
     },
     {
      "task": "高可靠电源系统关键件交付",
      "type": "重大节点",
      "group": "pending",
      "plan_start": "2026-10-12",
      "plan_end": "2026-11-15",
      "actual_start": null,
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "中"
     },
     {
      "task": "高可靠电源系统联调准备",
      "type": "重要节点",
      "group": "overdue_open",
      "plan_start": "2026-11-30",
      "plan_end": "2027-01-04",
      "actual_start": "2026-11-30",
      "actual_end": null,
      "delay_days": 12,
      "risk_level": "高"
     },
     {
      "task": "高可靠电源系统综合联试",
      "type": "里程碑",
      "group": "abnormal",
      "plan_start": "2027-01-18",
      "plan_end": "2027-02-23",
      "actual_start": "2027-01-18",
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "高"
     }
    ]
   },
   {
    "project_no": "XM-2026-C08",
    "subsystem": "电子分系统",
    "dept": "电子室",
    "status": "延期",
    "segments": [
     {
      "task": "电子载荷组件需求基线评审",
      "type": "里程碑",
      "group": "on_time",
      "plan_start": "2026-08-06",
      "plan_end": "2026-09-07",
      "actual_start": "2026-08-06",
      "actual_end": "2026-09-06",
      "delay_days": 0,
      "risk_level": ""
     },
     {
      "task": "电子载荷组件详细设计评审",
      "type": "重要节点",
      "group": "overdue_done",
      "plan_start": "2026-09-24",
      "plan_end": "2026-10-27",
      "actual_start": "2026-09-24",
      "actual_end": "2026-11-05",
      "delay_days": 9,
      "risk_level": "中"
     },
     {
      "task": "电子载荷组件关键件交付",
      "type": "重大节点",
      "group": "pending",
      "plan_start": "2026-11-12",
      "plan_end": "2026-12-16",
      "actual_start": null,
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "中"
     },
     {
      "task": "电子载荷组件联调准备",
      "type": "重要节点",
      "group": "overdue_open",
      "plan_start": "2026-12-31",
      "plan_end": "2027-02-04",
      "actual_start": "2026-12-31",
      "actual_end": null,
      "delay_days": 15,
      "risk_level": "高"
     },
     {
      "task": "电子载荷组件综合联试",
      "type": "里程碑",
      "group": "abnormal",
      "plan_start": "2027-02-18",
      "plan_end": "2027-03-26",
      "actual_start": "2027-02-18",
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "高"
     }
    ]
   },
   {
    "project_no": "XM-2026-C09",
    "subsystem": "测控分系统",
    "dept": "测控室",
    "status": "延期",
    "segments": [
     {
      "task": "测控链路系统需求基线评审",
      "type": "里程碑",
      "group": "on_time",
      "plan_start": "2026-09-06",
      "plan_end": "2026-10-08",
      "actual_start": "2026-09-06",
      "actual_end": "2026-10-07",
      "delay_days": 0,
      "risk_level": ""
     },
     {
      "task": "测控链路系统详细设计评审",
      "type": "重要节点",
      "group": "overdue_done",
      "plan_start": "2026-10-25",
      "plan_end": "2026-11-27",
      "actual_start": "2026-10-25",
      "actual_end": "2026-12-04",
      "delay_days": 7,
      "risk_level": "中"
     },
     {
      "task": "测控链路系统关键件交付",
      "type": "重大节点",
      "group": "pending",
      "plan_start": "2026-12-13",
      "plan_end": "2027-01-16",
      "actual_start": null,
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "中"
     },
     {
      "task": "测控链路系统联调准备",
      "type": "重要节点",
      "group": "overdue_open",
      "plan_start": "2027-01-31",
      "plan_end": "2027-03-07",
      "actual_start": "2027-01-31",
      "actual_end": null,
      "delay_days": 10,
      "risk_level": "高"
     },
     {
      "task": "测控链路系统综合联试",
      "type": "里程碑",
      "group": "abnormal",
      "plan_start": "2027-03-21",
      "plan_end": "2027-04-26",
      "actual_start": "2027-03-21",
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "高"
     }
    ]
   },
   {
    "project_no": "XM-2026-C10",
    "subsystem": "试验分系统",
    "dept": "试验室",
    "status": "延期",
    "segments": [
     {
      "task": "环境试验保障平台需求基线评审",
      "type": "里程碑",
      "group": "on_time",
      "plan_start": "2026-10-06",
      "plan_end": "2026-11-07",
      "actual_start": "2026-10-06",
      "actual_end": "2026-11-06",
      "delay_days": 0,
      "risk_level": ""
     },
     {
      "task": "环境试验保障平台详细设计评审",
      "type": "重要节点",
      "group": "overdue_done",
      "plan_start": "2026-11-24",
      "plan_end": "2026-12-27",
      "actual_start": "2026-11-24",
      "actual_end": "2027-01-03",
      "delay_days": 7,
      "risk_level": "中"
     },
     {
      "task": "环境试验保障平台关键件交付",
      "type": "重大节点",
      "group": "pending",
      "plan_start": "2027-01-12",
      "plan_end": "2027-02-15",
      "actual_start": null,
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "中"
     },
     {
      "task": "环境试验保障平台联调准备",
      "type": "重要节点",
      "group": "overdue_open",
      "plan_start": "2027-03-02",
      "plan_end": "2027-04-06",
      "actual_start": "2027-03-02",
      "actual_end": null,
      "delay_days": 13,
      "risk_level": "高"
     },
     {
      "task": "环境试验保障平台综合联试",
      "type": "里程碑",
      "group": "abnormal",
      "plan_start": "2027-04-20",
      "plan_end": "2027-05-26",
      "actual_start": "2027-04-20",
      "actual_end": null,
      "delay_days": 0,
      "risk_level": "高"
     }
    ]
   }
  ],
  "upcoming": [
   {
    "project_no": "XM-2026-C06",
    "task": "复合结构组件关键件交付",
    "node_type": "重大节点",
    "dept": "结构室",
    "owner": "周工",
    "plan_date": "2026-10-16",
    "days_left": 2,
    "status": "正常待完成",
    "risk_level": "中"
   },
   {
    "project_no": "XM-2026-C03",
    "task": "姿轨动力系统综合联试",
    "node_type": "里程碑",
    "dept": "动力室",
    "owner": "赵工",
    "plan_date": "2026-10-24",
    "days_left": 10,
    "status": "不正常待变更",
    "risk_level": "高"
   },
   {
    "project_no": "XM-2026-C07",
    "task": "高可靠电源系统关键件交付",
    "node_type": "重大节点",
    "dept": "电源室",
    "owner": "宋工",
    "plan_date": "2026-11-15",
    "days_left": 32,
    "status": "正常待完成",
    "risk_level": "中"
   },
   {
    "project_no": "XM-2026-C04",
    "task": "惯导制导系统综合联试",
    "node_type": "里程碑",
    "dept": "制导室",
    "owner": "林工",
    "plan_date": "2026-11-24",
    "days_left": 41,
    "status": "不正常待变更",
    "risk_level": "高"
   }
  ]
 },
 "risk": {
  "total": 10,
  "high": 4,
  "mid": 3,
  "low": 3,
  "released": 5,
  "open": 5,
  "release_rate": 50.0,
  "by_level": [
   {
    "name": "高",
    "value": 4
   },
   {
    "name": "中",
    "value": 3
   },
   {
    "name": "低",
    "value": 3
   }
  ],
  "by_category": [
   {
    "name": "其他",
    "value": 1
   },
   {
    "name": "成本",
    "value": 1
   },
   {
    "name": "技术",
    "value": 2
   },
   {
    "name": "设计",
    "value": 2
   },
   {
    "name": "质量",
    "value": 2
   },
   {
    "name": "进度",
    "value": 2
   }
  ],
  "by_status": [
   {
    "name": "已释放",
    "value": 5
   },
   {
    "name": "未释放",
    "value": 5
   }
  ],
  "by_project": [
   {
    "project_no": "XM-2026-C01",
    "高": 1,
    "中": 0,
    "低": 0,
    "open": 0
   },
   {
    "project_no": "XM-2026-C02",
    "高": 0,
    "中": 1,
    "低": 0,
    "open": 1
   },
   {
    "project_no": "XM-2026-C03",
    "高": 0,
    "中": 0,
    "低": 1,
    "open": 0
   },
   {
    "project_no": "XM-2026-C04",
    "高": 1,
    "中": 0,
    "低": 0,
    "open": 1
   },
   {
    "project_no": "XM-2026-C05",
    "高": 0,
    "中": 1,
    "低": 0,
    "open": 0
   },
   {
    "project_no": "XM-2026-C06",
    "高": 0,
    "中": 0,
    "低": 1,
    "open": 1
   },
   {
    "project_no": "XM-2026-C07",
    "高": 1,
    "中": 0,
    "低": 0,
    "open": 0
   },
   {
    "project_no": "XM-2026-C08",
    "高": 0,
    "中": 1,
    "低": 0,
    "open": 1
   },
   {
    "project_no": "XM-2026-C09",
    "高": 0,
    "中": 0,
    "低": 1,
    "open": 0
   },
   {
    "project_no": "XM-2026-C10",
    "高": 1,
    "中": 0,
    "低": 0,
    "open": 1
   }
  ],
  "by_dept": [
   {
    "dept": "总体室",
    "高": 1,
    "中": 0,
    "低": 0
   },
   {
    "dept": "控制室",
    "高": 0,
    "中": 1,
    "低": 0
   },
   {
    "dept": "动力室",
    "高": 0,
    "中": 0,
    "低": 1
   },
   {
    "dept": "制导室",
    "高": 1,
    "中": 0,
    "低": 0
   },
   {
    "dept": "软件室",
    "高": 0,
    "中": 1,
    "低": 0
   },
   {
    "dept": "结构室",
    "高": 0,
    "中": 0,
    "低": 1
   },
   {
    "dept": "电源室",
    "高": 1,
    "中": 0,
    "低": 0
   },
   {
    "dept": "电子室",
    "高": 0,
    "中": 1,
    "低": 0
   },
   {
    "dept": "测控室",
    "高": 0,
    "中": 0,
    "低": 1
   },
   {
    "dept": "试验室",
    "高": 1,
    "中": 0,
    "低": 0
   }
  ],
  "monthly": [
   {
    "month": "2026-04",
    "new": 1,
    "released": 0
   },
   {
    "month": "2026-05",
    "new": 1,
    "released": 1
   },
   {
    "month": "2026-06",
    "new": 1,
    "released": 0
   },
   {
    "month": "2026-07",
    "new": 1,
    "released": 1
   },
   {
    "month": "2026-08",
    "new": 1,
    "released": 0
   },
   {
    "month": "2026-09",
    "new": 1,
    "released": 1
   },
   {
    "month": "2026-10",
    "new": 1,
    "released": 0
   },
   {
    "month": "2026-11",
    "new": 1,
    "released": 1
   },
   {
    "month": "2026-12",
    "new": 1,
    "released": 0
   },
   {
    "month": "2027-01",
    "new": 1,
    "released": 1
   }
  ],
  "list": [
   {
    "project_no": "XM-2026-C04",
    "name": "惯导制导系统设计风险",
    "category": "设计",
    "level": "高",
    "phase": "初样研制",
    "dept": "制导室",
    "owner": "林工",
    "submit": "2026-07-13",
    "status": "未释放",
    "measure": "冻结接口边界并补充设计复核",
    "progress": "措施执行中，尚未达到释放条件",
    "age_days": 93
   },
   {
    "project_no": "XM-2026-C10",
    "name": "环境试验保障平台设计风险",
    "category": "设计",
    "level": "高",
    "phase": "联调准备",
    "dept": "试验室",
    "owner": "柳工",
    "submit": "2027-01-12",
    "status": "未释放",
    "measure": "冻结接口边界并补充设计复核",
    "progress": "措施执行中，尚未达到释放条件",
    "age_days": 0
   },
   {
    "project_no": "XM-2026-C02",
    "name": "飞控执行机构进度风险",
    "category": "进度",
    "level": "中",
    "phase": "初样研制",
    "dept": "控制室",
    "owner": "陈工",
    "submit": "2026-05-15",
    "status": "未释放",
    "measure": "拉通周计划并前置关键资源排产",
    "progress": "措施执行中，尚未达到释放条件",
    "age_days": 152
   },
   {
    "project_no": "XM-2026-C08",
    "name": "电子载荷组件进度风险",
    "category": "进度",
    "level": "中",
    "phase": "联调准备",
    "dept": "电子室",
    "owner": "徐工",
    "submit": "2026-11-12",
    "status": "未释放",
    "measure": "拉通周计划并前置关键资源排产",
    "progress": "措施执行中，尚未达到释放条件",
    "age_days": 0
   },
   {
    "project_no": "XM-2026-C06",
    "name": "复合结构组件其他风险",
    "category": "其他",
    "level": "低",
    "phase": "联调准备",
    "dept": "结构室",
    "owner": "周工",
    "submit": "2026-09-12",
    "status": "未释放",
    "measure": "建立专项台账并按周通报处置",
    "progress": "措施执行中，尚未达到释放条件",
    "age_days": 32
   },
   {
    "project_no": "XM-2026-C01",
    "name": "综合统筹平台技术风险",
    "category": "技术",
    "level": "高",
    "phase": "初样研制",
    "dept": "总体室",
    "owner": "王工",
    "submit": "2026-04-14",
    "status": "已释放",
    "measure": "组织专题评审并增加仿真验证轮次",
    "progress": "措施已闭环，风险释放",
    "age_days": 42
   },
   {
    "project_no": "XM-2026-C07",
    "name": "高可靠电源系统技术风险",
    "category": "技术",
    "level": "高",
    "phase": "联调准备",
    "dept": "电源室",
    "owner": "宋工",
    "submit": "2026-10-12",
    "status": "已释放",
    "measure": "组织专题评审并增加仿真验证轮次",
    "progress": "措施已闭环，风险释放",
    "age_days": 42
   },
   {
    "project_no": "XM-2026-C05",
    "name": "实时软件平台质量风险",
    "category": "质量",
    "level": "中",
    "phase": "初样研制",
    "dept": "软件室",
    "owner": "沈工",
    "submit": "2026-08-12",
    "status": "已释放",
    "measure": "补充筛选试验并闭环质量问题",
    "progress": "措施已闭环，风险释放",
    "age_days": 42
   },
   {
    "project_no": "XM-2026-C03",
    "name": "姿轨动力系统成本风险",
    "category": "成本",
    "level": "低",
    "phase": "初样研制",
    "dept": "动力室",
    "owner": "赵工",
    "submit": "2026-06-12",
    "status": "已释放",
    "measure": "同步替代件报价与降本方案",
    "progress": "措施已闭环，风险释放",
    "age_days": 42
   },
   {
    "project_no": "XM-2026-C09",
    "name": "测控链路系统质量风险",
    "category": "质量",
    "level": "低",
    "phase": "联调准备",
    "dept": "测控室",
    "owner": "田工",
    "submit": "2026-12-13",
    "status": "已释放",
    "measure": "补充筛选试验并闭环质量问题",
    "progress": "措施已闭环，风险释放",
    "age_days": 42
   }
  ],
  "measure_closure": {
   "total": 10,
   "closed": 5
  }
 },
 "quality": {
  "total": 10,
  "zero_done": 3,
  "open": 7,
  "new_this_month": 1,
  "zero_rate": 30.0,
  "remaining_ratio": 70.0,
  "plan_submit_rate": 50.0,
  "health": 36.0,
  "by_status": [
   {
    "name": "已完成技术和管理归零",
    "value": 3
   },
   {
    "name": "已完成技术归零",
    "value": 3
   },
   {
    "name": "已完成管理归零",
    "value": 2
   },
   {
    "name": "未完成归零",
    "value": 2
   }
  ],
  "by_category": [
   {
    "name": "设计",
    "value": 2
   },
   {
    "name": "元器件",
    "value": 1
   },
   {
    "name": "其他",
    "value": 1
   },
   {
    "name": "外协",
    "value": 1
   },
   {
    "name": "工艺",
    "value": 1
   },
   {
    "name": "操作",
    "value": 1
   },
   {
    "name": "环境",
    "value": 1
   },
   {
    "name": "管理",
    "value": 1
   },
   {
    "name": "软件",
    "value": 1
   }
  ],
  "by_project": [
   {
    "project_no": "XM-2026-C01",
    "total": 1,
    "open": 0
   },
   {
    "project_no": "XM-2026-C02",
    "total": 1,
    "open": 1
   },
   {
    "project_no": "XM-2026-C03",
    "total": 1,
    "open": 1
   },
   {
    "project_no": "XM-2026-C04",
    "total": 1,
    "open": 1
   },
   {
    "project_no": "XM-2026-C05",
    "total": 1,
    "open": 0
   },
   {
    "project_no": "XM-2026-C06",
    "total": 1,
    "open": 1
   },
   {
    "project_no": "XM-2026-C07",
    "total": 1,
    "open": 1
   },
   {
    "project_no": "XM-2026-C08",
    "total": 1,
    "open": 1
   },
   {
    "project_no": "XM-2026-C09",
    "total": 1,
    "open": 0
   },
   {
    "project_no": "XM-2026-C10",
    "total": 1,
    "open": 1
   }
  ],
  "by_dept": [
   {
    "dept": "总体室",
    "total": 1,
    "open": 0
   },
   {
    "dept": "控制室",
    "total": 1,
    "open": 1
   },
   {
    "dept": "动力室",
    "total": 1,
    "open": 1
   },
   {
    "dept": "制导室",
    "total": 1,
    "open": 1
   },
   {
    "dept": "软件室",
    "total": 1,
    "open": 0
   },
   {
    "dept": "结构室",
    "total": 1,
    "open": 1
   },
   {
    "dept": "电源室",
    "total": 1,
    "open": 1
   },
   {
    "dept": "电子室",
    "total": 1,
    "open": 1
   },
   {
    "dept": "测控室",
    "total": 1,
    "open": 0
   },
   {
    "dept": "试验室",
    "total": 1,
    "open": 1
   }
  ],
  "monthly": [
   {
    "month": "2026-04",
    "new": 1,
    "zeroed": 0
   },
   {
    "month": "2026-05",
    "new": 1,
    "zeroed": 1
   },
   {
    "month": "2026-06",
    "new": 1,
    "zeroed": 1
   },
   {
    "month": "2026-07",
    "new": 1,
    "zeroed": 1
   },
   {
    "month": "2026-08",
    "new": 1,
    "zeroed": 0
   },
   {
    "month": "2026-09",
    "new": 1,
    "zeroed": 1
   },
   {
    "month": "2026-10",
    "new": 1,
    "zeroed": 1
   },
   {
    "month": "2026-11",
    "new": 1,
    "zeroed": 1
   },
   {
    "month": "2026-12",
    "new": 1,
    "zeroed": 0
   },
   {
    "month": "2027-01",
    "new": 1,
    "zeroed": 1
   }
  ],
  "list": [
   {
    "project_no": "XM-2026-C04",
    "name": "惯导制导系统制导计算机异常问题",
    "category": "元器件",
    "dept": "制导室",
    "team": "林工团队",
    "issued": "2026-07-07",
    "status": "未完成归零",
    "progress": "问题定位与归零措施执行中",
    "plan_synced": "否",
    "age_days": 99
   },
   {
    "project_no": "XM-2026-C08",
    "name": "电子载荷组件载荷处理模块异常问题",
    "category": "环境",
    "dept": "电子室",
    "team": "徐工团队",
    "issued": "2026-11-06",
    "status": "未完成归零",
    "progress": "问题定位与归零措施执行中",
    "plan_synced": "否",
    "age_days": 0
   },
   {
    "project_no": "XM-2026-C03",
    "name": "姿轨动力系统动力控制组件异常问题",
    "category": "管理",
    "dept": "动力室",
    "team": "赵工团队",
    "issued": "2026-06-06",
    "status": "已完成管理归零",
    "progress": "管理归零已完成，技术验证收口中",
    "plan_synced": "是",
    "age_days": 30
   },
   {
    "project_no": "XM-2026-C07",
    "name": "高可靠电源系统电源管理单元异常问题",
    "category": "软件",
    "dept": "电源室",
    "team": "宋工团队",
    "issued": "2026-10-06",
    "status": "已完成管理归零",
    "progress": "管理归零已完成，技术验证收口中",
    "plan_synced": "否",
    "age_days": 30
   },
   {
    "project_no": "XM-2026-C02",
    "name": "飞控执行机构飞控控制器异常问题",
    "category": "工艺",
    "dept": "控制室",
    "team": "陈工团队",
    "issued": "2026-05-09",
    "status": "已完成技术归零",
    "progress": "技术归零完成，等待管理归零确认",
    "plan_synced": "是",
    "age_days": 28
   },
   {
    "project_no": "XM-2026-C06",
    "name": "复合结构组件主承力舱段异常问题",
    "category": "外协",
    "dept": "结构室",
    "team": "周工团队",
    "issued": "2026-09-06",
    "status": "已完成技术归零",
    "progress": "技术归零完成，等待管理归零确认",
    "plan_synced": "是",
    "age_days": 28
   },
   {
    "project_no": "XM-2026-C10",
    "name": "环境试验保障平台综合试验工装异常问题",
    "category": "设计",
    "dept": "试验室",
    "team": "柳工团队",
    "issued": "2027-01-06",
    "status": "已完成技术归零",
    "progress": "技术归零完成，等待管理归零确认",
    "plan_synced": "否",
    "age_days": 28
   },
   {
    "project_no": "XM-2026-C01",
    "name": "综合统筹平台综合控制机异常问题",
    "category": "设计",
    "dept": "总体室",
    "team": "王工团队",
    "issued": "2026-04-08",
    "status": "已完成技术和管理归零",
    "progress": "归零完成，已形成技术与管理双闭环",
    "plan_synced": "否",
    "age_days": 32
   },
   {
    "project_no": "XM-2026-C05",
    "name": "实时软件平台实时软件构件异常问题",
    "category": "操作",
    "dept": "软件室",
    "team": "沈工团队",
    "issued": "2026-08-06",
    "status": "已完成技术和管理归零",
    "progress": "归零完成，已形成技术与管理双闭环",
    "plan_synced": "是",
    "age_days": 32
   },
   {
    "project_no": "XM-2026-C09",
    "name": "测控链路系统测控主机异常问题",
    "category": "其他",
    "dept": "测控室",
    "team": "田工团队",
    "issued": "2026-12-07",
    "status": "已完成技术和管理归零",
    "progress": "归零完成，已形成技术与管理双闭环",
    "plan_synced": "是",
    "age_days": 32
   }
  ],
  "measure_closure": {
   "total": 10,
   "closed": 8
  }
 },
 "tech": {
  "total": 10,
  "signed": 5,
  "unsigned": 5,
  "reform_done": 3,
  "reform_pending": 4,
  "reform_na": 3,
  "open": 5,
  "signature_rate": 50.0,
  "reform_rate": 42.9,
  "unsigned_ratio": 50.0,
  "health": 47.2,
  "by_category": [
   {
    "name": "I",
    "value": 4,
    "signed": 1,
    "unsigned": 3
   },
   {
    "name": "II",
    "value": 3,
    "signed": 2,
    "unsigned": 1
   },
   {
    "name": "III",
    "value": 3,
    "signed": 2,
    "unsigned": 1
   }
  ],
  "by_signature": [
   {
    "name": "已提出需求，已签署",
    "value": 2
   },
   {
    "name": "已提出需求，未签署",
    "value": 1
   },
   {
    "name": "已提出需求，未评估评审",
    "value": 2
   },
   {
    "name": "已评估评审，已签署",
    "value": 3
   },
   {
    "name": "已评估评审，未签署",
    "value": 2
   }
  ],
  "by_reform": [
   {
    "name": "已落实整改",
    "value": 3
   },
   {
    "name": "整改中",
    "value": 4
   },
   {
    "name": "不涉及",
    "value": 3
   }
  ],
  "by_project": [
   {
    "project_no": "XM-2026-C01",
    "total": 1,
    "signed": 1,
    "open": 0
   },
   {
    "project_no": "XM-2026-C02",
    "total": 1,
    "signed": 0,
    "open": 1
   },
   {
    "project_no": "XM-2026-C03",
    "total": 1,
    "signed": 1,
    "open": 0
   },
   {
    "project_no": "XM-2026-C04",
    "total": 1,
    "signed": 0,
    "open": 1
   },
   {
    "project_no": "XM-2026-C05",
    "total": 1,
    "signed": 1,
    "open": 0
   },
   {
    "project_no": "XM-2026-C06",
    "total": 1,
    "signed": 0,
    "open": 1
   },
   {
    "project_no": "XM-2026-C07",
    "total": 1,
    "signed": 0,
    "open": 1
   },
   {
    "project_no": "XM-2026-C08",
    "total": 1,
    "signed": 1,
    "open": 0
   },
   {
    "project_no": "XM-2026-C09",
    "total": 1,
    "signed": 1,
    "open": 0
   },
   {
    "project_no": "XM-2026-C10",
    "total": 1,
    "signed": 0,
    "open": 1
   }
  ],
  "by_dept": [
   {
    "dept": "总体室",
    "total": 1,
    "signed": 1,
    "unsigned": 0
   },
   {
    "dept": "控制室",
    "total": 1,
    "signed": 0,
    "unsigned": 1
   },
   {
    "dept": "动力室",
    "total": 1,
    "signed": 1,
    "unsigned": 0
   },
   {
    "dept": "制导室",
    "total": 1,
    "signed": 0,
    "unsigned": 1
   },
   {
    "dept": "软件室",
    "total": 1,
    "signed": 1,
    "unsigned": 0
   },
   {
    "dept": "结构室",
    "total": 1,
    "signed": 0,
    "unsigned": 1
   },
   {
    "dept": "电源室",
    "total": 1,
    "signed": 0,
    "unsigned": 1
   },
   {
    "dept": "电子室",
    "total": 1,
    "signed": 1,
    "unsigned": 0
   },
   {
    "dept": "测控室",
    "total": 1,
    "signed": 1,
    "unsigned": 0
   },
   {
    "dept": "试验室",
    "total": 1,
    "signed": 0,
    "unsigned": 1
   }
  ],
  "monthly": [
   {
    "month": "2026-03",
    "new": 1,
    "signed": 1
   },
   {
    "month": "2026-04",
    "new": 1,
    "signed": 0
   },
   {
    "month": "2026-05",
    "new": 1,
    "signed": 1
   },
   {
    "month": "2026-06",
    "new": 1,
    "signed": 0
   },
   {
    "month": "2026-07",
    "new": 1,
    "signed": 1
   },
   {
    "month": "2026-08",
    "new": 1,
    "signed": 0
   },
   {
    "month": "2026-09",
    "new": 1,
    "signed": 0
   },
   {
    "month": "2026-10",
    "new": 1,
    "signed": 1
   },
   {
    "month": "2026-11",
    "new": 1,
    "signed": 1
   },
   {
    "month": "2026-12",
    "new": 1,
    "signed": 0
   }
  ],
  "list": [
   {
    "project_no": "XM-2026-C02",
    "name": "飞控执行机构技术状态调整",
    "object": "飞控控制器",
    "category": "II",
    "dept": "控制室",
    "owner": "陈工",
    "submitted": "2026-04-23",
    "signature": "已提出需求，未评估评审",
    "signed": false,
    "reform": "整改中",
    "review": "已提出需求，等待评估评审"
   },
   {
    "project_no": "XM-2026-C04",
    "name": "惯导制导系统技术状态调整",
    "object": "制导计算机",
    "category": "I",
    "dept": "制导室",
    "owner": "林工",
    "submitted": "2026-06-21",
    "signature": "已评估评审，未签署",
    "signed": false,
    "reform": "整改中",
    "review": "已评估评审已通过"
   },
   {
    "project_no": "XM-2026-C06",
    "name": "复合结构组件技术状态调整",
    "object": "主承力舱段",
    "category": "III",
    "dept": "结构室",
    "owner": "周工",
    "submitted": "2026-08-21",
    "signature": "已提出需求，未签署",
    "signed": false,
    "reform": "不涉及",
    "review": "已提出需求，未签署"
   },
   {
    "project_no": "XM-2026-C07",
    "name": "高可靠电源系统技术状态调整",
    "object": "电源管理单元",
    "category": "I",
    "dept": "电源室",
    "owner": "宋工",
    "submitted": "2026-09-20",
    "signature": "已提出需求，未评估评审",
    "signed": false,
    "reform": "整改中",
    "review": "已提出需求，等待评估评审"
   },
   {
    "project_no": "XM-2026-C10",
    "name": "环境试验保障平台技术状态调整",
    "object": "综合试验工装",
    "category": "I",
    "dept": "试验室",
    "owner": "柳工",
    "submitted": "2026-12-21",
    "signature": "已评估评审，未签署",
    "signed": false,
    "reform": "整改中",
    "review": "已评估评审已通过"
   },
   {
    "project_no": "XM-2026-C01",
    "name": "综合统筹平台技术状态调整",
    "object": "综合控制机",
    "category": "I",
    "dept": "总体室",
    "owner": "王工",
    "submitted": "2026-03-23",
    "signature": "已评估评审，已签署",
    "signed": true,
    "reform": "已落实整改",
    "review": "已评估评审已通过"
   },
   {
    "project_no": "XM-2026-C03",
    "name": "姿轨动力系统技术状态调整",
    "object": "动力控制组件",
    "category": "III",
    "dept": "动力室",
    "owner": "赵工",
    "submitted": "2026-05-21",
    "signature": "已提出需求，已签署",
    "signed": true,
    "reform": "不涉及",
    "review": "已提出需求，已签署"
   },
   {
    "project_no": "XM-2026-C05",
    "name": "实时软件平台技术状态调整",
    "object": "实时软件构件",
    "category": "II",
    "dept": "软件室",
    "owner": "沈工",
    "submitted": "2026-07-21",
    "signature": "已评估评审，已签署",
    "signed": true,
    "reform": "已落实整改",
    "review": "已评估评审已通过"
   },
   {
    "project_no": "XM-2026-C08",
    "name": "电子载荷组件技术状态调整",
    "object": "载荷处理模块",
    "category": "II",
    "dept": "电子室",
    "owner": "徐工",
    "submitted": "2026-10-21",
    "signature": "已评估评审，已签署",
    "signed": true,
    "reform": "已落实整改",
    "review": "已评估评审已通过"
   },
   {
    "project_no": "XM-2026-C09",
    "name": "测控链路系统技术状态调整",
    "object": "测控主机",
    "category": "III",
    "dept": "测控室",
    "owner": "田工",
    "submitted": "2026-11-21",
    "signature": "已提出需求，已签署",
    "signed": true,
    "reform": "不涉及",
    "review": "已提出需求，已签署"
   }
  ],
  "measure_closure": {
   "total": 10,
   "closed": 6
  }
 },
 "budget": {
  "snapshot_date": "2026-08-12",
  "total": 5870.0,
  "executed": 4035.62,
  "prepaid": 1163.12,
  "book": 2033.78,
  "payable": 838.72,
  "remaining": 1834.38,
  "execution_rate": 68.7,
  "book_rate": 50.4,
  "payable_ratio": 20.8,
  "item_cnt": 25,
  "overrun_cnt": 4,
  "overrun_amount": 108.72,
  "health": 82.6,
  "composition": [
   {
    "name": "预付账款",
    "value": 1163.12
   },
   {
    "name": "账面成本",
    "value": 2033.78
   },
   {
    "name": "应付账款",
    "value": 838.72
   }
  ],
  "by_lab": [
   {
    "lab": "总体室",
    "budget": 280.0,
    "executed": 213.2,
    "rate": 76.1
   },
   {
    "lab": "控制室",
    "budget": 534.0,
    "executed": 418.86,
    "rate": 78.4
   },
   {
    "lab": "动力室",
    "budget": 352.0,
    "executed": 146.8,
    "rate": 41.7
   },
   {
    "lab": "制导室",
    "budget": 642.0,
    "executed": 590.26,
    "rate": 91.9
   },
   {
    "lab": "软件室",
    "budget": 424.0,
    "executed": 173.2,
    "rate": 40.8
   },
   {
    "lab": "结构室",
    "budget": 750.0,
    "executed": 670.3,
    "rate": 89.4
   },
   {
    "lab": "电源室",
    "budget": 496.0,
    "executed": 331.8,
    "rate": 66.9
   },
   {
    "lab": "电子室",
    "budget": 858.0,
    "executed": 518.72,
    "rate": 60.5
   },
   {
    "lab": "测控室",
    "budget": 568.0,
    "executed": 523.68,
    "rate": 92.2
   },
   {
    "lab": "试验室",
    "budget": 966.0,
    "executed": 448.8,
    "rate": 46.5
   }
  ],
  "by_project": [
   {
    "project_no": "XM-2026-C01",
    "budget": 280.0,
    "executed": 213.2,
    "rate": 76.1
   },
   {
    "project_no": "XM-2026-C02",
    "budget": 534.0,
    "executed": 418.86,
    "rate": 78.4
   },
   {
    "project_no": "XM-2026-C03",
    "budget": 352.0,
    "executed": 146.8,
    "rate": 41.7
   },
   {
    "project_no": "XM-2026-C04",
    "budget": 642.0,
    "executed": 590.26,
    "rate": 91.9
   },
   {
    "project_no": "XM-2026-C05",
    "budget": 424.0,
    "executed": 173.2,
    "rate": 40.8
   },
   {
    "project_no": "XM-2026-C06",
    "budget": 750.0,
    "executed": 670.3,
    "rate": 89.4
   },
   {
    "project_no": "XM-2026-C07",
    "budget": 496.0,
    "executed": 331.8,
    "rate": 66.9
   },
   {
    "project_no": "XM-2026-C08",
    "budget": 858.0,
    "executed": 518.72,
    "rate": 60.5
   },
   {
    "project_no": "XM-2026-C09",
    "budget": 568.0,
    "executed": 523.68,
    "rate": 92.2
   },
   {
    "project_no": "XM-2026-C10",
    "budget": 966.0,
    "executed": 448.8,
    "rate": 46.5
   }
  ],
  "items": [
   {
    "project_no": "XM-2026-C02",
    "budget_no": "YS-2026-C02-01",
    "subtopic": "飞控执行机构-总体方案设计",
    "lab": "控制室",
    "budget": 138.0,
    "prepaid": 23.18,
    "book": 92.74,
    "payable": 38.64,
    "executed": 154.56,
    "remaining": -16.56,
    "rate": 112.0,
    "overrun": true
   },
   {
    "project_no": "XM-2026-C04",
    "budget_no": "YS-2026-C04-02",
    "subtopic": "惯导制导系统-关键件研制",
    "lab": "制导室",
    "budget": 214.0,
    "prepaid": 35.95,
    "book": 143.81,
    "payable": 59.92,
    "executed": 239.68,
    "remaining": -25.68,
    "rate": 112.0,
    "overrun": true
   },
   {
    "project_no": "XM-2026-C06",
    "budget_no": "YS-2026-C06-03",
    "subtopic": "复合结构组件-联调与验证",
    "lab": "结构室",
    "budget": 290.0,
    "prepaid": 48.72,
    "book": 194.88,
    "payable": 81.2,
    "executed": 324.8,
    "remaining": -34.8,
    "rate": 112.0,
    "overrun": true
   },
   {
    "project_no": "XM-2026-C09",
    "budget_no": "YS-2026-C09-01",
    "subtopic": "测控链路系统-总体方案设计",
    "lab": "测控室",
    "budget": 264.0,
    "prepaid": 44.35,
    "book": 177.41,
    "payable": 73.92,
    "executed": 295.68,
    "remaining": -31.68,
    "rate": 112.0,
    "overrun": true
   },
   {
    "project_no": "XM-2026-C01",
    "budget_no": "YS-2026-C01-02",
    "subtopic": "综合统筹平台-关键件研制",
    "lab": "总体室",
    "budget": 160.0,
    "prepaid": 29.44,
    "book": 95.68,
    "payable": 22.08,
    "executed": 147.2,
    "remaining": 12.8,
    "rate": 92.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C04",
    "budget_no": "YS-2026-C04-01",
    "subtopic": "惯导制导系统-总体方案设计",
    "lab": "制导室",
    "budget": 174.0,
    "prepaid": 32.02,
    "book": 104.05,
    "payable": 24.01,
    "executed": 160.08,
    "remaining": 13.92,
    "rate": 92.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C06",
    "budget_no": "YS-2026-C06-02",
    "subtopic": "复合结构组件-关键件研制",
    "lab": "结构室",
    "budget": 250.0,
    "prepaid": 46.0,
    "book": 149.5,
    "payable": 34.5,
    "executed": 230.0,
    "remaining": 20.0,
    "rate": 92.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C08",
    "budget_no": "YS-2026-C08-03",
    "subtopic": "电子载荷组件-联调与验证",
    "lab": "电子室",
    "budget": 326.0,
    "prepaid": 59.98,
    "book": 194.95,
    "payable": 44.99,
    "executed": 299.92,
    "remaining": 26.08,
    "rate": 92.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C02",
    "budget_no": "YS-2026-C02-02",
    "subtopic": "飞控执行机构-关键件研制",
    "lab": "控制室",
    "budget": 178.0,
    "prepaid": 13.35,
    "book": 60.08,
    "payable": 60.07,
    "executed": 133.5,
    "remaining": 44.5,
    "rate": 75.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C04",
    "budget_no": "YS-2026-C04-03",
    "subtopic": "惯导制导系统-联调与验证",
    "lab": "制导室",
    "budget": 254.0,
    "prepaid": 19.05,
    "book": 85.73,
    "payable": 85.72,
    "executed": 190.5,
    "remaining": 63.5,
    "rate": 75.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C07",
    "budget_no": "YS-2026-C07-01",
    "subtopic": "高可靠电源系统-总体方案设计",
    "lab": "电源室",
    "budget": 228.0,
    "prepaid": 17.1,
    "book": 76.95,
    "payable": 76.95,
    "executed": 171.0,
    "remaining": 57.0,
    "rate": 75.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C09",
    "budget_no": "YS-2026-C09-02",
    "subtopic": "测控链路系统-关键件研制",
    "lab": "测控室",
    "budget": 304.0,
    "prepaid": 22.8,
    "book": 102.6,
    "payable": 102.6,
    "executed": 228.0,
    "remaining": 76.0,
    "rate": 75.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C02",
    "budget_no": "YS-2026-C02-03",
    "subtopic": "飞控执行机构-联调与验证",
    "lab": "控制室",
    "budget": 218.0,
    "prepaid": 78.48,
    "book": 39.24,
    "payable": 13.08,
    "executed": 130.8,
    "remaining": 87.2,
    "rate": 60.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C05",
    "budget_no": "YS-2026-C05-01",
    "subtopic": "实时软件平台-总体方案设计",
    "lab": "软件室",
    "budget": 192.0,
    "prepaid": 69.12,
    "book": 34.56,
    "payable": 11.52,
    "executed": 115.2,
    "remaining": 76.8,
    "rate": 60.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C07",
    "budget_no": "YS-2026-C07-02",
    "subtopic": "高可靠电源系统-关键件研制",
    "lab": "电源室",
    "budget": 268.0,
    "prepaid": 96.48,
    "book": 48.24,
    "payable": 16.08,
    "executed": 160.8,
    "remaining": 107.2,
    "rate": 60.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C10",
    "budget_no": "YS-2026-C10-01",
    "subtopic": "环境试验保障平台-总体方案设计",
    "lab": "试验室",
    "budget": 282.0,
    "prepaid": 101.52,
    "book": 50.76,
    "payable": 16.92,
    "executed": 169.2,
    "remaining": 112.8,
    "rate": 60.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C01",
    "budget_no": "YS-2026-C01-01",
    "subtopic": "综合统筹平台-总体方案设计",
    "lab": "总体室",
    "budget": 120.0,
    "prepaid": 26.4,
    "book": 33.0,
    "payable": 6.6,
    "executed": 66.0,
    "remaining": 54.0,
    "rate": 55.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C03",
    "budget_no": "YS-2026-C03-02",
    "subtopic": "姿轨动力系统-关键件研制",
    "lab": "动力室",
    "budget": 196.0,
    "prepaid": 43.12,
    "book": 53.9,
    "payable": 10.78,
    "executed": 107.8,
    "remaining": 88.2,
    "rate": 55.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C06",
    "budget_no": "YS-2026-C06-01",
    "subtopic": "复合结构组件-总体方案设计",
    "lab": "结构室",
    "budget": 210.0,
    "prepaid": 46.2,
    "book": 57.75,
    "payable": 11.55,
    "executed": 115.5,
    "remaining": 94.5,
    "rate": 55.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C08",
    "budget_no": "YS-2026-C08-02",
    "subtopic": "电子载荷组件-关键件研制",
    "lab": "电子室",
    "budget": 286.0,
    "prepaid": 62.92,
    "book": 78.65,
    "payable": 15.73,
    "executed": 157.3,
    "remaining": 128.7,
    "rate": 55.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C10",
    "budget_no": "YS-2026-C10-03",
    "subtopic": "环境试验保障平台-联调与验证",
    "lab": "试验室",
    "budget": 362.0,
    "prepaid": 79.64,
    "book": 99.55,
    "payable": 19.91,
    "executed": 199.1,
    "remaining": 162.9,
    "rate": 55.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C03",
    "budget_no": "YS-2026-C03-01",
    "subtopic": "姿轨动力系统-总体方案设计",
    "lab": "动力室",
    "budget": 156.0,
    "prepaid": 27.3,
    "book": 9.75,
    "payable": 1.95,
    "executed": 39.0,
    "remaining": 117.0,
    "rate": 25.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C05",
    "budget_no": "YS-2026-C05-02",
    "subtopic": "实时软件平台-关键件研制",
    "lab": "软件室",
    "budget": 232.0,
    "prepaid": 40.6,
    "book": 14.5,
    "payable": 2.9,
    "executed": 58.0,
    "remaining": 174.0,
    "rate": 25.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C08",
    "budget_no": "YS-2026-C08-01",
    "subtopic": "电子载荷组件-总体方案设计",
    "lab": "电子室",
    "budget": 246.0,
    "prepaid": 43.05,
    "book": 15.38,
    "payable": 3.07,
    "executed": 61.5,
    "remaining": 184.5,
    "rate": 25.0,
    "overrun": false
   },
   {
    "project_no": "XM-2026-C10",
    "budget_no": "YS-2026-C10-02",
    "subtopic": "环境试验保障平台-关键件研制",
    "lab": "试验室",
    "budget": 322.0,
    "prepaid": 56.35,
    "book": 20.12,
    "payable": 4.03,
    "executed": 80.5,
    "remaining": 241.5,
    "rate": 25.0,
    "overrun": false
   }
  ]
 },
 "material": {
  "total": 10,
  "delivered": 6,
  "installed": 6,
  "overdue": 2,
  "long_cycle": 6,
  "outsourced": 6,
  "affects_major": 4,
  "by_stage": [
   {
    "name": "已上装",
    "value": 6
   },
   {
    "name": "已检验",
    "value": 0
   },
   {
    "name": "已到货",
    "value": 0
   },
   {
    "name": "待到货",
    "value": 2
   },
   {
    "name": "逾期未到货",
    "value": 2
   }
  ],
  "by_risk": [
   {
    "name": "高",
    "value": 3
   },
   {
    "name": "中",
    "value": 1
   },
   {
    "name": "低",
    "value": 6
   }
  ],
  "by_dept": [
   {
    "dept": "总体室",
    "total": 1,
    "delivered": 1
   },
   {
    "dept": "控制室",
    "total": 1,
    "delivered": 1
   },
   {
    "dept": "动力室",
    "total": 1,
    "delivered": 0
   },
   {
    "dept": "制导室",
    "total": 1,
    "delivered": 1
   },
   {
    "dept": "软件室",
    "total": 1,
    "delivered": 1
   },
   {
    "dept": "结构室",
    "total": 1,
    "delivered": 0
   },
   {
    "dept": "电源室",
    "total": 1,
    "delivered": 1
   },
   {
    "dept": "电子室",
    "total": 1,
    "delivered": 0
   },
   {
    "dept": "测控室",
    "total": 1,
    "delivered": 1
   },
   {
    "dept": "试验室",
    "total": 1,
    "delivered": 0
   }
  ],
  "list": [
   {
    "project_no": "XM-2026-C03",
    "pbs_no": "PBS-C03-001",
    "name": "动力控制组件",
    "source": "外协",
    "supplier": "航天动力",
    "long_cycle": "是",
    "contract_delivery": "2026-06-05",
    "actual_delivery": null,
    "stage": "逾期未到货",
    "risk_level": "中",
    "affects_major": "是",
    "progress": "供应商正在加急排产，尚未到货",
    "dept": "动力室"
   },
   {
    "project_no": "XM-2026-C06",
    "pbs_no": "PBS-C06-001",
    "name": "主承力舱段结构件",
    "source": "外协",
    "supplier": "江南机械",
    "long_cycle": "是",
    "contract_delivery": "2026-09-05",
    "actual_delivery": null,
    "stage": "逾期未到货",
    "risk_level": "高",
    "affects_major": "是",
    "progress": "供应商正在加急排产，尚未到货",
    "dept": "结构室"
   },
   {
    "project_no": "XM-2026-C08",
    "pbs_no": "PBS-C08-001",
    "name": "载荷处理模块",
    "source": "外协",
    "supplier": "航电电子",
    "long_cycle": "是",
    "contract_delivery": "2026-11-05",
    "actual_delivery": null,
    "stage": "待到货",
    "risk_level": "高",
    "affects_major": "是",
    "progress": "供应商正在加急排产，尚未到货",
    "dept": "电子室"
   },
   {
    "project_no": "XM-2026-C10",
    "pbs_no": "PBS-C10-001",
    "name": "综合试验工装",
    "source": "外协",
    "supplier": "航试装备",
    "long_cycle": "是",
    "contract_delivery": "2027-01-05",
    "actual_delivery": null,
    "stage": "待到货",
    "risk_level": "高",
    "affects_major": "是",
    "progress": "供应商正在加急排产，尚未到货",
    "dept": "试验室"
   },
   {
    "project_no": "XM-2026-C01",
    "pbs_no": "PBS-C01-001",
    "name": "综合控制机机箱",
    "source": "自研",
    "supplier": "—",
    "long_cycle": "否",
    "contract_delivery": "2026-04-07",
    "actual_delivery": "2026-04-06",
    "stage": "已上装",
    "risk_level": "低",
    "affects_major": "否",
    "progress": "已完成到货检验并进入装配",
    "dept": "总体室"
   },
   {
    "project_no": "XM-2026-C02",
    "pbs_no": "PBS-C02-001",
    "name": "飞控控制器样机",
    "source": "外协",
    "supplier": "中航智控",
    "long_cycle": "是",
    "contract_delivery": "2026-05-08",
    "actual_delivery": "2026-05-08",
    "stage": "已上装",
    "risk_level": "低",
    "affects_major": "否",
    "progress": "已完成到货检验并进入装配",
    "dept": "控制室"
   },
   {
    "project_no": "XM-2026-C04",
    "pbs_no": "PBS-C04-001",
    "name": "制导计算机板卡",
    "source": "外协",
    "supplier": "中电十三所",
    "long_cycle": "是",
    "contract_delivery": "2026-07-06",
    "actual_delivery": "2026-07-05",
    "stage": "已上装",
    "risk_level": "低",
    "affects_major": "否",
    "progress": "已完成到货检验并进入装配",
    "dept": "制导室"
   },
   {
    "project_no": "XM-2026-C05",
    "pbs_no": "PBS-C05-001",
    "name": "实时软件构件包",
    "source": "自研",
    "supplier": "—",
    "long_cycle": "否",
    "contract_delivery": "2026-08-05",
    "actual_delivery": "2026-08-05",
    "stage": "已上装",
    "risk_level": "低",
    "affects_major": "否",
    "progress": "已完成到货检验并进入装配",
    "dept": "软件室"
   },
   {
    "project_no": "XM-2026-C07",
    "pbs_no": "PBS-C07-001",
    "name": "电源管理单元",
    "source": "自研",
    "supplier": "—",
    "long_cycle": "否",
    "contract_delivery": "2026-10-05",
    "actual_delivery": "2026-10-04",
    "stage": "已上装",
    "risk_level": "低",
    "affects_major": "否",
    "progress": "已完成到货检验并进入装配",
    "dept": "电源室"
   },
   {
    "project_no": "XM-2026-C09",
    "pbs_no": "PBS-C09-001",
    "name": "测控主机样机",
    "source": "自研",
    "supplier": "—",
    "long_cycle": "否",
    "contract_delivery": "2026-12-06",
    "actual_delivery": "2026-12-07",
    "stage": "已上装",
    "risk_level": "低",
    "affects_major": "否",
    "progress": "已完成到货检验并进入装配",
    "dept": "测控室"
   }
  ]
 },
 "eqp": {
  "milestone_names": [
   "发布公示",
   "完成招标",
   "合同签署",
   "设备到货",
   "设备测试投入使用",
   "设备验收",
   "档案归档"
  ],
  "status_names": [
   "按期完成",
   "逾期完成",
   "逾期未完成",
   "临期未完成",
   "未到期",
   "数据异常",
   "不需要"
  ],
  "device_cnt": 12,
  "top_cnt": 2,
  "contract_signed_cnt": 6,
  "contract_sign_rate": 50.0,
  "arrived_cnt": 3,
  "accepted_cnt": 0,
  "milestone_needed": 81,
  "milestone_done": 29,
  "milestone_progress_rate": 35.8,
  "on_time_rate": 72.4,
  "overdue_milestone_cnt": 2,
  "due_soon_cnt": 7,
  "lagging_device_cnt": 3,
  "watch_device_cnt": 6,
  "approved_amount": 5724.0,
  "contract_amount": 2957.7,
  "paid_amount": 1195.27,
  "unpaid_amount": 1762.43,
  "payment_rate": 40.4,
  "by_health": [
   {
    "name": "正常",
    "value": 3
   },
   {
    "name": "关注",
    "value": 6
   },
   {
    "name": "滞后",
    "value": 3
   }
  ],
  "milestone_matrix": [
   {
    "name": "发布公示",
    "按期完成": 8,
    "逾期完成": 2,
    "逾期未完成": 0,
    "临期未完成": 1,
    "未到期": 0,
    "数据异常": 0,
    "不需要": 1
   },
   {
    "name": "完成招标",
    "按期完成": 6,
    "逾期完成": 2,
    "逾期未完成": 0,
    "临期未完成": 2,
    "未到期": 1,
    "数据异常": 0,
    "不需要": 1
   },
   {
    "name": "合同签署",
    "按期完成": 4,
    "逾期完成": 2,
    "逾期未完成": 1,
    "临期未完成": 1,
    "未到期": 4,
    "数据异常": 0,
    "不需要": 0
   },
   {
    "name": "设备到货",
    "按期完成": 2,
    "逾期完成": 1,
    "逾期未完成": 0,
    "临期未完成": 1,
    "未到期": 8,
    "数据异常": 0,
    "不需要": 0
   },
   {
    "name": "设备测试投入使用",
    "按期完成": 1,
    "逾期完成": 1,
    "逾期未完成": 0,
    "临期未完成": 1,
    "未到期": 9,
    "数据异常": 0,
    "不需要": 0
   },
   {
    "name": "设备验收",
    "按期完成": 0,
    "逾期完成": 0,
    "逾期未完成": 1,
    "临期未完成": 1,
    "未到期": 10,
    "数据异常": 0,
    "不需要": 0
   },
   {
    "name": "档案归档",
    "按期完成": 0,
    "逾期完成": 0,
    "逾期未完成": 0,
    "临期未完成": 0,
    "未到期": 11,
    "数据异常": 1,
    "不需要": 0
   }
  ],
  "by_unit": [
   {
    "unit": "测控总体部",
    "devices": 3,
    "contract": 1249.0,
    "paid": 336.3,
    "overdue": 1
   },
   {
    "unit": "光电研究室",
    "devices": 1,
    "contract": 842.8,
    "paid": 252.84,
    "overdue": 0
   },
   {
    "unit": "信息中心",
    "devices": 1,
    "contract": 386.4,
    "paid": 270.48,
    "overdue": 0
   },
   {
    "unit": "通信研究室",
    "devices": 2,
    "contract": 294.5,
    "paid": 206.15,
    "overdue": 1
   },
   {
    "unit": "试验保障部",
    "devices": 2,
    "contract": 185.0,
    "paid": 129.5,
    "overdue": 0
   },
   {
    "unit": "电磁兼容实验室",
    "devices": 1,
    "contract": 0.0,
    "paid": 0.0,
    "overdue": 0
   },
   {
    "unit": "计量站",
    "devices": 2,
    "contract": 0.0,
    "paid": 0.0,
    "overdue": 0
   }
  ],
  "payment_monthly": [
   {
    "month": "2026-06",
    "planned": 88.35,
    "paid": 88.35
   },
   {
    "month": "2026-07",
    "planned": 115.92,
    "paid": 115.92
   },
   {
    "month": "2026-08",
    "planned": 173.3,
    "paid": 173.3
   },
   {
    "month": "2026-09",
    "planned": 490.86,
    "paid": 490.86
   },
   {
    "month": "2026-10",
    "planned": 438.86,
    "paid": 326.84
   },
   {
    "month": "2026-11",
    "planned": 96.6,
    "paid": 0
   },
   {
    "month": "2026-12",
    "planned": 545.85,
    "paid": 0
   },
   {
    "month": "2027-01",
    "planned": 337.12,
    "paid": 0
   },
   {
    "month": "2027-02",
    "planned": 32.0,
    "paid": 0
   },
   {
    "month": "2027-03",
    "planned": 490.95,
    "paid": 0
   },
   {
    "month": "2027-04",
    "planned": 0.0,
    "paid": 0
   },
   {
    "month": "2027-05",
    "planned": 0.0,
    "paid": 0
   },
   {
    "month": "2027-06",
    "planned": 0.0,
    "paid": 0
   },
   {
    "month": "2027-09",
    "planned": 0.0,
    "paid": 0
   },
   {
    "month": "2027-11",
    "planned": 34.04,
    "paid": 0
   },
   {
    "month": "2027-12",
    "planned": 9.25,
    "paid": 0
   }
  ],
  "payment_by_node": [
   {
    "name": "预付款",
    "planned": 887.31,
    "paid": 848.91,
    "overdue": 1
   },
   {
    "name": "到货款",
    "planned": 1183.08,
    "paid": 346.36,
    "overdue": 0
   },
   {
    "name": "验收款",
    "planned": 739.42,
    "paid": 0,
    "overdue": 0
   },
   {
    "name": "质保金",
    "planned": 147.88,
    "paid": 0,
    "overdue": 0
   }
  ],
  "tree": [
   {
    "seq": "一",
    "device_no": "EQP-01",
    "parent": null,
    "name": "XX测控系统设备",
    "level": 0,
    "is_leaf": false,
    "top": "EQP-01",
    "unit": "测控总体部",
    "person": "王建国",
    "deadline": "2027-06-30",
    "approved": 3644.0,
    "contract": 2772.7,
    "paid": 1065.77,
    "unpaid": 1706.93,
    "leaf_cnt": 7,
    "needed": 47,
    "done": 21,
    "overdue": 2,
    "due_soon": 2,
    "health": "滞后",
    "conflict": false,
    "milestones": null
   },
   {
    "seq": "（一）",
    "device_no": "EQP-01-01",
    "parent": "EQP-01",
    "name": "测量分系统",
    "level": 1,
    "is_leaf": false,
    "top": "EQP-01",
    "unit": "测控总体部",
    "person": "李明",
    "deadline": "2027-06-30",
    "approved": 2684.0,
    "contract": 2478.2,
    "paid": 859.62,
    "unpaid": 1618.58,
    "leaf_cnt": 5,
    "needed": 33,
    "done": 14,
    "overdue": 1,
    "due_soon": 2,
    "health": "滞后",
    "conflict": false,
    "milestones": null
   },
   {
    "seq": "1",
    "device_no": "EQP-01-01-001",
    "parent": "EQP-01-01",
    "name": "高精度测量雷达",
    "level": 2,
    "is_leaf": true,
    "top": "EQP-01",
    "unit": "测控总体部",
    "person": "李明",
    "deadline": "2027-05-31",
    "approved": 1180.0,
    "contract": 1121.0,
    "paid": 336.3,
    "unpaid": 784.7,
    "leaf_cnt": 1,
    "needed": 7,
    "done": 3,
    "overdue": 0,
    "due_soon": 0,
    "health": "关注",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": true,
      "plan_start": "2026-05-31",
      "plan_end": "2026-06-30",
      "actual_start": "2026-05-31",
      "actual_end": "2026-07-20",
      "status": "逾期完成",
      "delay_days": 20
     },
     {
      "name": "完成招标",
      "needed": true,
      "plan_start": "2026-06-30",
      "plan_end": "2026-07-31",
      "actual_start": "2026-07-20",
      "actual_end": "2026-08-05",
      "status": "逾期完成",
      "delay_days": 5
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-07-31",
      "plan_end": "2026-08-31",
      "actual_start": "2026-08-05",
      "actual_end": "2026-09-20",
      "status": "逾期完成",
      "delay_days": 20
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2026-08-31",
      "plan_end": "2026-11-30",
      "actual_start": "2026-09-20",
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2026-11-30",
      "plan_end": "2027-01-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2027-01-31",
      "plan_end": "2027-02-28",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "档案归档",
      "needed": true,
      "plan_start": "2027-02-28",
      "plan_end": "2027-03-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     }
    ]
   },
   {
    "seq": "2",
    "device_no": "EQP-01-01-002",
    "parent": "EQP-01-01",
    "name": "光电跟踪仪",
    "level": 2,
    "is_leaf": true,
    "top": "EQP-01",
    "unit": "光电研究室",
    "person": "赵磊",
    "deadline": "2027-04-30",
    "approved": 860.0,
    "contract": 842.8,
    "paid": 252.84,
    "unpaid": 589.96,
    "leaf_cnt": 1,
    "needed": 7,
    "done": 3,
    "overdue": 0,
    "due_soon": 0,
    "health": "正常",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": true,
      "plan_start": "2026-07-01",
      "plan_end": "2026-07-31",
      "actual_start": "2026-07-01",
      "actual_end": "2026-07-31",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "完成招标",
      "needed": true,
      "plan_start": "2026-07-31",
      "plan_end": "2026-08-31",
      "actual_start": "2026-07-31",
      "actual_end": "2026-08-31",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-08-31",
      "plan_end": "2026-09-30",
      "actual_start": "2026-08-31",
      "actual_end": "2026-09-27",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2026-09-30",
      "plan_end": "2026-12-31",
      "actual_start": "2026-09-27",
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2026-12-31",
      "plan_end": "2027-01-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2027-01-31",
      "plan_end": "2027-02-28",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "档案归档",
      "needed": true,
      "plan_start": "2027-02-28",
      "plan_end": "2027-03-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     }
    ]
   },
   {
    "seq": "3",
    "device_no": "EQP-01-01-003",
    "parent": "EQP-01-01",
    "name": "数据处理服务器集群",
    "level": 2,
    "is_leaf": true,
    "top": "EQP-01",
    "unit": "信息中心",
    "person": "孙婷",
    "deadline": "2027-03-31",
    "approved": 420.0,
    "contract": 386.4,
    "paid": 270.48,
    "unpaid": 115.92,
    "leaf_cnt": 1,
    "needed": 5,
    "done": 3,
    "overdue": 0,
    "due_soon": 1,
    "health": "关注",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": false,
      "plan_start": null,
      "plan_end": null,
      "actual_start": null,
      "actual_end": null,
      "status": "不需要",
      "delay_days": 0
     },
     {
      "name": "完成招标",
      "needed": false,
      "plan_start": null,
      "plan_end": null,
      "actual_start": null,
      "actual_end": null,
      "status": "不需要",
      "delay_days": 0
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-05-31",
      "plan_end": "2026-06-30",
      "actual_start": "2026-05-31",
      "actual_end": "2026-06-24",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2026-06-30",
      "plan_end": "2026-08-31",
      "actual_start": "2026-06-24",
      "actual_end": "2026-08-28",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2026-08-31",
      "plan_end": "2026-09-30",
      "actual_start": "2026-08-28",
      "actual_end": "2026-09-30",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2026-09-30",
      "plan_end": "2026-10-31",
      "actual_start": "2026-09-30",
      "actual_end": null,
      "status": "临期未完成",
      "delay_days": 0
     },
     {
      "name": "档案归档",
      "needed": true,
      "plan_start": "2026-10-31",
      "plan_end": "2026-11-30",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     }
    ]
   },
   {
    "seq": "4",
    "device_no": "EQP-01-01-004",
    "parent": "EQP-01-01",
    "name": "时统设备",
    "level": 2,
    "is_leaf": false,
    "top": "EQP-01",
    "unit": "测控总体部",
    "person": "周强",
    "deadline": "2027-03-31",
    "approved": 224.0,
    "contract": 128.0,
    "paid": 0.0,
    "unpaid": 128.0,
    "leaf_cnt": 2,
    "needed": 14,
    "done": 5,
    "overdue": 1,
    "due_soon": 1,
    "health": "滞后",
    "conflict": true,
    "milestones": null
   },
   {
    "seq": "4.1",
    "device_no": "EQP-01-01-004-01",
    "parent": "EQP-01-01-004",
    "name": "GPS时统接收机",
    "level": 3,
    "is_leaf": false,
    "top": "EQP-01",
    "unit": "测控总体部",
    "person": "周强",
    "deadline": "2027-02-28",
    "approved": 96.0,
    "contract": 0.0,
    "paid": 0.0,
    "unpaid": 0.0,
    "leaf_cnt": 1,
    "needed": 7,
    "done": 2,
    "overdue": 1,
    "due_soon": 1,
    "health": "滞后",
    "conflict": false,
    "milestones": null
   },
   {
    "seq": "4.1.1",
    "device_no": "EQP-01-01-004-01-01",
    "parent": "EQP-01-01-004-01",
    "name": "GPS授时天线单元",
    "level": 4,
    "is_leaf": true,
    "top": "EQP-01",
    "unit": "测控总体部",
    "person": "周强",
    "deadline": "2027-02-28",
    "approved": 96.0,
    "contract": 0.0,
    "paid": 0.0,
    "unpaid": 0.0,
    "leaf_cnt": 1,
    "needed": 7,
    "done": 2,
    "overdue": 1,
    "due_soon": 1,
    "health": "滞后",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": true,
      "plan_start": "2026-05-31",
      "plan_end": "2026-06-30",
      "actual_start": "2026-05-31",
      "actual_end": "2026-06-30",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "完成招标",
      "needed": true,
      "plan_start": "2026-06-30",
      "plan_end": "2026-07-31",
      "actual_start": "2026-06-30",
      "actual_end": "2026-07-31",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-07-31",
      "plan_end": "2026-08-31",
      "actual_start": "2026-07-31",
      "actual_end": null,
      "status": "逾期未完成",
      "delay_days": 44
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2026-08-31",
      "plan_end": "2026-10-31",
      "actual_start": "2026-07-31",
      "actual_end": null,
      "status": "临期未完成",
      "delay_days": 0
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2026-10-31",
      "plan_end": "2026-11-30",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2026-11-30",
      "plan_end": "2026-12-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "档案归档",
      "needed": true,
      "plan_start": "2026-12-31",
      "plan_end": "2027-01-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     }
    ]
   },
   {
    "seq": "4.2",
    "device_no": "EQP-01-01-004-02",
    "parent": "EQP-01-01-004",
    "name": "北斗时统接收机",
    "level": 3,
    "is_leaf": true,
    "top": "EQP-01",
    "unit": "测控总体部",
    "person": "周强",
    "deadline": "2027-02-28",
    "approved": 128.0,
    "contract": 128.0,
    "paid": 0.0,
    "unpaid": 128.0,
    "leaf_cnt": 1,
    "needed": 7,
    "done": 3,
    "overdue": 0,
    "due_soon": 0,
    "health": "正常",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": true,
      "plan_start": "2026-07-01",
      "plan_end": "2026-07-31",
      "actual_start": "2026-07-01",
      "actual_end": "2026-07-31",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "完成招标",
      "needed": true,
      "plan_start": "2026-07-31",
      "plan_end": "2026-08-31",
      "actual_start": "2026-07-31",
      "actual_end": "2026-08-28",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-08-31",
      "plan_end": "2026-09-30",
      "actual_start": "2026-08-28",
      "actual_end": "2026-09-24",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2026-09-30",
      "plan_end": "2026-11-30",
      "actual_start": "2026-09-24",
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2026-11-30",
      "plan_end": "2026-12-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2026-12-31",
      "plan_end": "2027-01-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "档案归档",
      "needed": true,
      "plan_start": "2027-01-31",
      "plan_end": "2027-02-28",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     }
    ]
   },
   {
    "seq": "（二）",
    "device_no": "EQP-01-02",
    "parent": "EQP-01",
    "name": "通信分系统",
    "level": 1,
    "is_leaf": false,
    "top": "EQP-01",
    "unit": "通信研究室",
    "person": "吴昊",
    "deadline": "2027-06-30",
    "approved": 960.0,
    "contract": 294.5,
    "paid": 206.15,
    "unpaid": 88.35,
    "leaf_cnt": 2,
    "needed": 14,
    "done": 7,
    "overdue": 1,
    "due_soon": 0,
    "health": "滞后",
    "conflict": false,
    "milestones": null
   },
   {
    "seq": "1",
    "device_no": "EQP-01-02-001",
    "parent": "EQP-01-02",
    "name": "卫星通信终端",
    "level": 2,
    "is_leaf": true,
    "top": "EQP-01",
    "unit": "通信研究室",
    "person": "吴昊",
    "deadline": "2027-07-31",
    "approved": 650.0,
    "contract": 0.0,
    "paid": 0.0,
    "unpaid": 0.0,
    "leaf_cnt": 1,
    "needed": 7,
    "done": 2,
    "overdue": 0,
    "due_soon": 0,
    "health": "正常",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": true,
      "plan_start": "2026-08-01",
      "plan_end": "2026-08-31",
      "actual_start": "2026-08-01",
      "actual_end": "2026-08-31",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "完成招标",
      "needed": true,
      "plan_start": "2026-08-31",
      "plan_end": "2026-09-30",
      "actual_start": "2026-08-31",
      "actual_end": "2026-09-28",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-09-30",
      "plan_end": "2026-11-30",
      "actual_start": "2026-09-28",
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2026-11-30",
      "plan_end": "2027-02-28",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2027-02-28",
      "plan_end": "2027-03-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2027-03-31",
      "plan_end": "2027-04-30",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "档案归档",
      "needed": true,
      "plan_start": "2027-04-30",
      "plan_end": "2027-05-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     }
    ]
   },
   {
    "seq": "2",
    "device_no": "EQP-01-02-002",
    "parent": "EQP-01-02",
    "name": "光传输设备",
    "level": 2,
    "is_leaf": true,
    "top": "EQP-01",
    "unit": "通信研究室",
    "person": "郑洁",
    "deadline": "2027-01-31",
    "approved": 310.0,
    "contract": 294.5,
    "paid": 206.15,
    "unpaid": 88.35,
    "leaf_cnt": 1,
    "needed": 7,
    "done": 5,
    "overdue": 1,
    "due_soon": 0,
    "health": "滞后",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": true,
      "plan_start": "2026-03-01",
      "plan_end": "2026-03-31",
      "actual_start": "2026-03-01",
      "actual_end": "2026-04-12",
      "status": "逾期完成",
      "delay_days": 12
     },
     {
      "name": "完成招标",
      "needed": true,
      "plan_start": "2026-03-31",
      "plan_end": "2026-04-30",
      "actual_start": "2026-04-12",
      "actual_end": "2026-05-12",
      "status": "逾期完成",
      "delay_days": 12
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-04-30",
      "plan_end": "2026-05-31",
      "actual_start": "2026-05-12",
      "actual_end": "2026-06-05",
      "status": "逾期完成",
      "delay_days": 5
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2026-05-31",
      "plan_end": "2026-07-31",
      "actual_start": "2026-06-05",
      "actual_end": "2026-08-12",
      "status": "逾期完成",
      "delay_days": 12
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2026-07-31",
      "plan_end": "2026-08-31",
      "actual_start": "2026-08-12",
      "actual_end": "2026-09-05",
      "status": "逾期完成",
      "delay_days": 5
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2026-08-31",
      "plan_end": "2026-09-30",
      "actual_start": "2026-09-05",
      "actual_end": null,
      "status": "逾期未完成",
      "delay_days": 14
     },
     {
      "name": "档案归档",
      "needed": true,
      "plan_start": "2026-09-30",
      "plan_end": "2026-11-30",
      "actual_start": "2026-09-05",
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     }
    ]
   },
   {
    "seq": "二",
    "device_no": "EQP-02",
    "parent": null,
    "name": "XX试验保障设备",
    "level": 0,
    "is_leaf": false,
    "top": "EQP-02",
    "unit": "试验保障部",
    "person": "钱伟",
    "deadline": "2027-09-30",
    "approved": 2080.0,
    "contract": 185.0,
    "paid": 129.5,
    "unpaid": 55.5,
    "leaf_cnt": 5,
    "needed": 34,
    "done": 8,
    "overdue": 0,
    "due_soon": 5,
    "health": "滞后",
    "conflict": false,
    "milestones": null
   },
   {
    "seq": "（一）",
    "device_no": "EQP-02-01",
    "parent": "EQP-02",
    "name": "环境试验分系统",
    "level": 1,
    "is_leaf": false,
    "top": "EQP-02",
    "unit": "试验保障部",
    "person": "钱伟",
    "deadline": "2027-09-30",
    "approved": 1705.0,
    "contract": 185.0,
    "paid": 129.5,
    "unpaid": 55.5,
    "leaf_cnt": 3,
    "needed": 20,
    "done": 5,
    "overdue": 0,
    "due_soon": 3,
    "health": "滞后",
    "conflict": false,
    "milestones": null
   },
   {
    "seq": "1",
    "device_no": "EQP-02-01-001",
    "parent": "EQP-02-01",
    "name": "温湿度试验箱",
    "level": 2,
    "is_leaf": true,
    "top": "EQP-02",
    "unit": "试验保障部",
    "person": "冯静",
    "deadline": "2027-03-31",
    "approved": 185.0,
    "contract": 185.0,
    "paid": 129.5,
    "unpaid": 55.5,
    "leaf_cnt": 1,
    "needed": 6,
    "done": 4,
    "overdue": 0,
    "due_soon": 1,
    "health": "滞后",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": true,
      "plan_start": "2026-05-01",
      "plan_end": "2026-05-31",
      "actual_start": "2026-05-01",
      "actual_end": "2026-05-28",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "完成招标",
      "needed": true,
      "plan_start": "2026-05-31",
      "plan_end": "2026-06-30",
      "actual_start": "2026-05-28",
      "actual_end": "2026-06-30",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-06-30",
      "plan_end": "2026-07-31",
      "actual_start": "2026-06-30",
      "actual_end": "2026-07-25",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2026-07-31",
      "plan_end": "2026-09-30",
      "actual_start": "2026-07-25",
      "actual_end": "2026-09-27",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2026-09-30",
      "plan_end": "2026-10-31",
      "actual_start": "2026-09-27",
      "actual_end": null,
      "status": "临期未完成",
      "delay_days": 0
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2026-10-31",
      "plan_end": "2026-11-30",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "档案归档",
      "needed": false,
      "plan_start": null,
      "plan_end": null,
      "actual_start": null,
      "actual_end": "2026-09-30",
      "status": "数据异常",
      "delay_days": 0
     }
    ]
   },
   {
    "seq": "2",
    "device_no": "EQP-02-01-002",
    "parent": "EQP-02-01",
    "name": "振动试验台",
    "level": 2,
    "is_leaf": true,
    "top": "EQP-02",
    "unit": "试验保障部",
    "person": "冯静",
    "deadline": "2027-06-30",
    "approved": 540.0,
    "contract": 0.0,
    "paid": 0.0,
    "unpaid": 0.0,
    "leaf_cnt": 1,
    "needed": 7,
    "done": 1,
    "overdue": 0,
    "due_soon": 1,
    "health": "关注",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": true,
      "plan_start": "2026-08-31",
      "plan_end": "2026-09-30",
      "actual_start": "2026-08-31",
      "actual_end": "2026-09-27",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "完成招标",
      "needed": true,
      "plan_start": "2026-09-30",
      "plan_end": "2026-10-31",
      "actual_start": "2026-09-27",
      "actual_end": null,
      "status": "临期未完成",
      "delay_days": 0
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-10-31",
      "plan_end": "2026-11-30",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2026-11-30",
      "plan_end": "2027-02-28",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2027-02-28",
      "plan_end": "2027-03-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2027-03-31",
      "plan_end": "2027-04-30",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "档案归档",
      "needed": true,
      "plan_start": "2027-04-30",
      "plan_end": "2027-05-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     }
    ]
   },
   {
    "seq": "3",
    "device_no": "EQP-02-01-003",
    "parent": "EQP-02-01",
    "name": "电磁兼容测试系统",
    "level": 2,
    "is_leaf": true,
    "top": "EQP-02",
    "unit": "电磁兼容实验室",
    "person": "陈晨",
    "deadline": "2027-08-31",
    "approved": 980.0,
    "contract": 0.0,
    "paid": 0.0,
    "unpaid": 0.0,
    "leaf_cnt": 1,
    "needed": 7,
    "done": 0,
    "overdue": 0,
    "due_soon": 1,
    "health": "关注",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": true,
      "plan_start": "2026-10-01",
      "plan_end": "2026-10-31",
      "actual_start": "2026-10-01",
      "actual_end": null,
      "status": "临期未完成",
      "delay_days": 0
     },
     {
      "name": "完成招标",
      "needed": true,
      "plan_start": "2026-10-31",
      "plan_end": "2026-11-30",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-11-30",
      "plan_end": "2027-01-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2027-01-31",
      "plan_end": "2027-05-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2027-05-31",
      "plan_end": "2027-07-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2027-07-31",
      "plan_end": "2027-08-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "档案归档",
      "needed": true,
      "plan_start": "2027-08-31",
      "plan_end": "2027-09-30",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     }
    ]
   },
   {
    "seq": "（二）",
    "device_no": "EQP-02-02",
    "parent": "EQP-02",
    "name": "计量校准分系统",
    "level": 1,
    "is_leaf": false,
    "top": "EQP-02",
    "unit": "计量站",
    "person": "褚红",
    "deadline": "2027-09-30",
    "approved": 375.0,
    "contract": 0.0,
    "paid": 0.0,
    "unpaid": 0.0,
    "leaf_cnt": 2,
    "needed": 14,
    "done": 3,
    "overdue": 0,
    "due_soon": 2,
    "health": "关注",
    "conflict": false,
    "milestones": null
   },
   {
    "seq": "1",
    "device_no": "EQP-02-02-001",
    "parent": "EQP-02-02",
    "name": "标准信号源",
    "level": 2,
    "is_leaf": true,
    "top": "EQP-02",
    "unit": "计量站",
    "person": "褚红",
    "deadline": "2027-04-30",
    "approved": 145.0,
    "contract": 0.0,
    "paid": 0.0,
    "unpaid": 0.0,
    "leaf_cnt": 1,
    "needed": 7,
    "done": 2,
    "overdue": 0,
    "due_soon": 1,
    "health": "关注",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": true,
      "plan_start": "2026-08-01",
      "plan_end": "2026-08-31",
      "actual_start": "2026-08-01",
      "actual_end": "2026-08-29",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "完成招标",
      "needed": true,
      "plan_start": "2026-08-31",
      "plan_end": "2026-09-30",
      "actual_start": "2026-08-29",
      "actual_end": "2026-09-30",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-09-30",
      "plan_end": "2026-10-31",
      "actual_start": "2026-09-30",
      "actual_end": null,
      "status": "临期未完成",
      "delay_days": 0
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2026-10-31",
      "plan_end": "2026-12-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2026-12-31",
      "plan_end": "2027-01-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2027-01-31",
      "plan_end": "2027-02-28",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "档案归档",
      "needed": true,
      "plan_start": "2027-02-28",
      "plan_end": "2027-03-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     }
    ]
   },
   {
    "seq": "2",
    "device_no": "EQP-02-02-002",
    "parent": "EQP-02-02",
    "name": "频谱分析仪",
    "level": 2,
    "is_leaf": true,
    "top": "EQP-02",
    "unit": "计量站",
    "person": "卫东",
    "deadline": "2027-05-31",
    "approved": 230.0,
    "contract": 0.0,
    "paid": 0.0,
    "unpaid": 0.0,
    "leaf_cnt": 1,
    "needed": 7,
    "done": 1,
    "overdue": 0,
    "due_soon": 1,
    "health": "关注",
    "conflict": false,
    "milestones": [
     {
      "name": "发布公示",
      "needed": true,
      "plan_start": "2026-08-31",
      "plan_end": "2026-09-30",
      "actual_start": "2026-08-31",
      "actual_end": "2026-09-24",
      "status": "按期完成",
      "delay_days": 0
     },
     {
      "name": "完成招标",
      "needed": true,
      "plan_start": "2026-09-30",
      "plan_end": "2026-10-31",
      "actual_start": "2026-09-24",
      "actual_end": null,
      "status": "临期未完成",
      "delay_days": 0
     },
     {
      "name": "合同签署",
      "needed": true,
      "plan_start": "2026-10-31",
      "plan_end": "2026-11-30",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备到货",
      "needed": true,
      "plan_start": "2026-11-30",
      "plan_end": "2027-01-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备测试投入使用",
      "needed": true,
      "plan_start": "2027-01-31",
      "plan_end": "2027-02-28",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "设备验收",
      "needed": true,
      "plan_start": "2027-02-28",
      "plan_end": "2027-03-31",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     },
     {
      "name": "档案归档",
      "needed": true,
      "plan_start": "2027-03-31",
      "plan_end": "2027-04-30",
      "actual_start": null,
      "actual_end": null,
      "status": "未到期",
      "delay_days": 0
     }
    ]
   }
  ]
 }
};
