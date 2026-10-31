(function () {
  'use strict';
  var roles = {
    leader: { name: '所级领导', short: '领', scope: 'ALL', edit: false, home: 101 },
    department: { name: '科研二部负责人', short: '部', scope: 'B', edit: false, home: 202 },
    curator: { name: '业务管理员 · 仅编排', short: '管', scope: 'ALL', edit: true, home: 101 },
    owner: { name: '大屏创建人', short: '创', scope: 'ALL', edit: false, home: 501 },
    admin: { name: '系统管理员', short: '系', scope: 'ALL', edit: true, home: 101 },
    visitor: { name: '未获授权的用户', short: '访', scope: 'NONE', edit: false, home: null }
  };
  var departments = { ALL: '全所', A: '科研一部', B: '科研二部' };
  var projects = [
    { id: 'P001', name: '多源数据融合平台', dept: 'A', year: 2026, progress: 86, budget: 420, spent: 316, status: '正常', owner: '项目负责人 A', deadline: '2026-12-20' },
    { id: 'P002', name: '高精度测量模块', dept: 'A', year: 2026, progress: 62, budget: 280, spent: 195, status: '关注', owner: '项目负责人 B', deadline: '2026-11-25' },
    { id: 'P003', name: '智能试验验证平台', dept: 'A', year: 2026, progress: 74, budget: 350, spent: 243, status: '正常', owner: '项目负责人 C', deadline: '2026-12-10' },
    { id: 'P004', name: '关键部件可靠性研究', dept: 'A', year: 2026, progress: 43, budget: 210, spent: 152, status: '延期', owner: '项目负责人 D', deadline: '2026-10-20' },
    { id: 'P005', name: '工程数据协同系统', dept: 'A', year: 2026, progress: 91, budget: 180, spent: 139, status: '正常', owner: '项目负责人 E', deadline: '2026-11-30' },
    { id: 'P006', name: '仿真计算环境升级', dept: 'A', year: 2026, progress: 100, budget: 160, spent: 151, status: '完成', owner: '项目负责人 F', deadline: '2026-09-30' },
    { id: 'P007', name: '复杂系统综合评估', dept: 'B', year: 2026, progress: 78, budget: 360, spent: 252, status: '正常', owner: '项目负责人 G', deadline: '2026-12-25' },
    { id: 'P008', name: '测试数据智能分析', dept: 'B', year: 2026, progress: 58, budget: 260, spent: 173, status: '关注', owner: '项目负责人 H', deadline: '2026-11-15' },
    { id: 'P009', name: '实验过程数字化', dept: 'B', year: 2026, progress: 82, budget: 240, spent: 167, status: '正常', owner: '项目负责人 I', deadline: '2026-12-18' },
    { id: 'P010', name: '质量追溯能力建设', dept: 'B', year: 2026, progress: 66, budget: 190, spent: 141, status: '正常', owner: '项目负责人 J', deadline: '2026-12-05' },
    { id: 'P011', name: '装备运行监测研究', dept: 'B', year: 2026, progress: 39, budget: 310, spent: 182, status: '延期', owner: '项目负责人 K', deadline: '2026-10-24' },
    { id: 'P012', name: '科研资源协同试点', dept: 'B', year: 2026, progress: 100, budget: 150, spent: 143, status: '完成', owner: '项目负责人 L', deadline: '2026-10-15' },
    { id: 'P013', name: '数据基础能力一期', dept: 'A', year: 2025, progress: 100, budget: 320, spent: 299, status: '完成', owner: '项目负责人 M', deadline: '2025-12-20' },
    { id: 'P014', name: '试验环境改造一期', dept: 'B', year: 2025, progress: 100, budget: 280, spent: 258, status: '完成', owner: '项目负责人 N', deadline: '2025-12-25' }
  ];
  var shared = ['leader', 'department', 'curator', 'owner'];
  var screens = [
    { id: 501, name: '项目综合运行看板', domain: '项目管理', kind: 'overview', published: true, owner: 'admin', grants: shared.slice(), version: 4 },
    { id: 502, name: '部门综合分析模板', domain: '项目管理', kind: 'department', published: true, owner: 'admin', grants: shared.slice(), version: 3 },
    { id: 503, name: '项目执行明细', domain: '项目管理', kind: 'detail', published: true, owner: 'admin', grants: shared.slice(), version: 5 },
    { id: 504, name: '重点项目内部研判', domain: '项目管理', kind: 'private', published: true, owner: 'owner', grants: [], version: 2 },
    { id: 505, name: '科研能力专题（草稿）', domain: '科研管理', kind: 'overview', published: false, owner: 'admin', grants: [], version: 0 }
  ];
  var config = {
    revision: 1, home: 101,
    homes: { leader: 101, department: 202, curator: 101, owner: 501, admin: 101 },
    nodes: [
      { id: 1, kind: 'group', parent: null, name: '全所态势', order: 10 },
      { id: 2, kind: 'group', parent: null, name: '部门分析', order: 20 },
      { id: 3, kind: 'group', parent: null, name: '业务明细', order: 30 },
      { id: 4, kind: 'group', parent: null, name: '专题汇报', order: 40 },
      { id: 5, kind: 'group', parent: null, name: '内部研判', order: 50 },
      { id: 101, kind: 'item', parent: 1, alias: '项目运行总览', screen: 501, level: 'OVERVIEW', dept: 'ALL', order: 10 },
      { id: 201, kind: 'item', parent: 2, alias: '科研一部', screen: 502, level: 'DEPARTMENT', dept: 'A', order: 10 },
      { id: 202, kind: 'item', parent: 2, alias: '科研二部', screen: 502, level: 'DEPARTMENT', dept: 'B', order: 20 },
      { id: 301, kind: 'item', parent: 3, alias: '项目执行明细', screen: 503, level: 'DETAIL', dept: 'ALL', order: 10 },
      { id: 401, kind: 'item', parent: 4, alias: '例会项目总览', screen: 501, level: 'OVERVIEW', dept: 'ALL', order: 10 },
      { id: 501, kind: 'item', parent: 5, alias: '重点项目内部研判', screen: 504, level: 'DETAIL', dept: 'ALL', order: 10 }
    ]
  };
  var taskDescriptions = [
    ['T01', '门户层级与接口详细设计', '梳理数据域、管理层级和数据范围，复用已有门户。', '查看三级浏览路径与交互说明', 'guide'],
    ['T02', '验收用例与测试基线准备', '六类角色、两部门、两年度、授权与异常场景。', '切换体验角色和演示场景', 'controls'],
    ['T03', '扩展门户编排与默认首页接口', '别名、排序、首页规则和并发保存的接口设计。', '体验配置保存和冲突；原型没有后端接口', 'editor'],
    ['T04', '门户可见内容与权限撤销校验', '目录、首页与直接链接使用一致的权限规则。', '模拟撤销共享与无权限链接', 'revoke'],
    ['T05', '领导首页与门户浏览体验', '默认总览、左右浏览、全屏及空／错／加载状态。', '进入默认首页', 'home'],
    ['T06', '门户目录与首页编排界面', '分组、菜单别名、层级、顺序和角色首页配置。', '打开门户编排', 'editor'],
    ['T07', '跨屏下钻与条件恢复', '总览到部门、项目；带入条件并支持返回恢复。', '进入科研一部并继续点击项目', 'department'],
    ['T08', '存量门户兼容与升级回退', '保留绑定与内容身份，复用同一屏，不修改业务数据。', '在编排中查看同屏多入口与恢复演示配置', 'controls'],
    ['T09', '端到端联调与兼容性能回归', '真实接口、PostgreSQL、Chrome95和规模验证。', '本原型只提供浏览器交互检查，不能替代产品联调', 'guide'],
    ['T10', 'QA业务验收与正式交付', '独立QA、业务走查、正式包与部署证据分别记录。', '查看Feature和Task原文；产品验收仍未执行', 'guide']
  ];
  window.PortalDemo = {
    data: { roles: roles, departments: departments, projects: projects, screens: screens, initialConfig: config, taskDescriptions: taskDescriptions },
    clone: function (value) { return JSON.parse(JSON.stringify(value)); },
    esc: function (value) { return String(value == null ? '' : value).replace(/[&<>"']/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]; }); },
    icon: function (name, extra) { return '<svg class="icon ' + (extra || '') + '" aria-hidden="true"><use href="#i-' + name + '"></use></svg>'; }
  };
}());
