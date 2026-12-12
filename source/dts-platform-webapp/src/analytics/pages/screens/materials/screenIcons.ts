import type { LucideIcon } from 'lucide-react';
import {
    Accessibility, Activity, AlarmClock, Ambulance, Anchor, Angry, Annoyed, Antenna, Apple, Archive, ArrowDown,
    ArrowDownRight, ArrowLeft, ArrowLeftRight, ArrowRight, ArrowUp, ArrowUpDown, ArrowUpRight, Atom, Award, Baby, Badge,
    BadgeDollarSign, Banknote, Barcode, Battery, BatteryCharging, Beer, Bell, Bike, Bird, Bitcoin, Book, BookOpen, Bot,
    Box, Boxes, BrainCircuit, Briefcase, Bug, Building, Building2, Bus, Cake, Calculator, Calendar, Camera, Car, Carrot,
    Castle, Cat, Cctv, ChartArea, ChartBar, ChartCandlestick, ChartColumn, ChartGantt, ChartLine, ChartNoAxesCombined,
    ChartPie, ChartScatter, Check, Cherry, ChevronsDown, ChevronsLeft, ChevronsRight, ChevronsUp, Church, Circle,
    CircleAlert, CircleParking, CircuitBoard, ClipboardCheck, ClipboardList, Clock, Cloud, CloudFog, CloudLightning,
    CloudRain, CloudSnow, CloudSun, Coffee, Cog, Coins, Compass, Cone, Construction, Contact, CornerDownRight,
    CornerUpLeft, Cpu, CreditCard, Croissant, Crosshair, Crown, Cylinder, Database, Diamond, Dna, Dog, DollarSign, Download,
    Drill, Droplets, Earth, Egg, Euro, Eye, Factory, Feather, File, FileChartColumn, FileCode, FileImage, Files,
    FileSpreadsheet, FileText, FileVideo, Fingerprint, FireExtinguisher, Fish, Flag, Flame, FlaskConical, Folder,
    FolderOpen, Forklift, Frown, Fuel, Funnel, Gauge, Globe, GraduationCap, Grab, Grape, Hammer, Hand, HandCoins, HandHeart,
    HandHelping, HandMetal, Handshake, HardDrive, HardHat, Headphones, Heart, HeartCrack, HeartPulse, Hexagon, Hospital,
    Hotel, Hourglass, House, IceCreamCone, IdCard, Info, JapaneseYen, Key, Keyboard, Landmark, Laptop, Laugh, LayoutGrid,
    Layers, Leaf, Lightbulb, Link, Locate, LocateFixed, Lock, LockOpen, Mail, Map as MapIcon, MapPin, MapPinned, Medal, Meh,
    MessageSquare, Microscope, Milestone, Milk, Monitor, Moon, MoonStar, Mountain, Mouse, MousePointer, MousePointerClick,
    MoveRight, MoveUpRight, Navigation, Navigation2, Network, Newspaper, Notebook, Octagon, Orbit, Package, PartyPopper,
    PawPrint, Pentagon, PersonStanding, Phone, PiggyBank, Pill, Pizza, Plane, Plug, Pointer, PoundSterling, Power,
    Printer, Pyramid, QrCode, Rabbit, Radar, Radio, RadioTower, Rainbow, Receipt, Recycle, RefreshCw, Repeat, Rocket,
    Route, Router, Satellite, SatelliteDish, Scale, Scan, ScanFace, School, Search, Server, Settings, Share2, Shell,
    Shield, ShieldAlert, ShieldCheck, Ship, ShoppingBag, ShoppingCart, Shrimp, Sigma, Signpost, Siren, Smartphone, Smile,
    SmilePlus, Snail, Snowflake, Soup, Sparkles, Speaker, Sprout, Square, Squirrel, Star, Stethoscope, Store, Sun,
    Sunrise, Sunset, Syringe, Tablet, Tag, Target, Telescope, Tent, Thermometer, ThumbsDown, ThumbsUp, Timer, Torus,
    Tractor, TrafficCone, TrainFront, Trash2, TreePine, Trees, TrendingDown, TrendingUp, Triangle, TriangleAlert, Trophy,
    Truck, Turtle, Tv, Umbrella, Upload, User, UserCheck, UserRound, Users, UsersRound, Vault, Wallet, Warehouse,
    Waves, Waypoints, Webcam, Wheat, Wifi, Wind, Wine, Workflow, Wrench, X, Zap,
} from 'lucide-react';

export type ScreenIconEntry = readonly [name: string, label: string, icon: LucideIcon];
export interface ScreenIconCategory {
    name: string;
    icons: readonly ScreenIconEntry[];
}

export const SCREEN_ICON_CATEGORIES: readonly ScreenIconCategory[] = [
    { name: '箭头', icons: [
        ['arrow-right', '向右箭头', ArrowRight], ['arrow-left', '向左箭头', ArrowLeft], ['arrow-up', '向上箭头', ArrowUp],
        ['arrow-down', '向下箭头', ArrowDown], ['arrow-up-right', '右上箭头', ArrowUpRight], ['arrow-down-right', '右下箭头', ArrowDownRight],
        ['arrow-left-right', '左右箭头', ArrowLeftRight], ['arrow-up-down', '上下箭头', ArrowUpDown], ['chevrons-right', '双右箭头', ChevronsRight],
        ['chevrons-left', '双左箭头', ChevronsLeft], ['chevrons-up', '双上箭头', ChevronsUp], ['chevrons-down', '双下箭头', ChevronsDown],
        ['corner-down-right', '转折箭头', CornerDownRight], ['corner-up-left', '回转箭头', CornerUpLeft], ['move-right', '长箭头', MoveRight],
        ['move-up-right', '斜长箭头', MoveUpRight], ['refresh-cw', '循环', RefreshCw], ['repeat', '往复', Repeat],
        ['trending-up', '上升趋势', TrendingUp], ['trending-down', '下降趋势', TrendingDown],
    ] },
    { name: '形状', icons: [
        ['circle', '圆形', Circle], ['square', '方形', Square], ['triangle', '三角形', Triangle], ['diamond', '菱形', Diamond],
        ['hexagon', '六边形', Hexagon], ['pentagon', '五边形', Pentagon], ['octagon', '八边形', Octagon], ['star', '星形', Star],
        ['heart', '心形', Heart], ['shield', '盾形', Shield], ['badge', '徽章', Badge], ['cylinder', '圆柱', Cylinder],
        ['cone', '圆锥', Cone], ['pyramid', '棱锥', Pyramid], ['torus', '圆环', Torus], ['box', '立方体', Box],
        ['layers', '图层', Layers], ['layout-grid', '网格', LayoutGrid],
    ] },
    { name: '天文天气', icons: [
        ['sun', '太阳', Sun], ['moon', '月亮', Moon], ['moon-star', '星月', MoonStar], ['sparkles', '星光', Sparkles],
        ['orbit', '轨道', Orbit], ['satellite', '卫星', Satellite], ['rocket', '火箭', Rocket], ['telescope', '望远镜', Telescope],
        ['earth', '地球', Earth], ['sunrise', '日出', Sunrise], ['sunset', '日落', Sunset], ['cloud', '多云', Cloud],
        ['cloud-sun', '晴转多云', CloudSun], ['cloud-rain', '降雨', CloudRain], ['cloud-snow', '降雪', CloudSnow],
        ['cloud-lightning', '雷电', CloudLightning], ['cloud-fog', '雾', CloudFog], ['wind', '风', Wind],
        ['snowflake', '雪花', Snowflake], ['rainbow', '彩虹', Rainbow], ['thermometer', '温度', Thermometer],
        ['droplets', '湿度', Droplets], ['umbrella', '雨伞', Umbrella],
    ] },
    { name: '动物', icons: [
        ['dog', '狗', Dog], ['cat', '猫', Cat], ['bird', '鸟', Bird], ['fish', '鱼', Fish], ['rabbit', '兔', Rabbit],
        ['squirrel', '松鼠', Squirrel], ['turtle', '龟', Turtle], ['snail', '蜗牛', Snail], ['shrimp', '虾', Shrimp],
        ['bug', '虫', Bug], ['shell', '贝壳', Shell], ['paw-print', '爪印', PawPrint], ['feather', '羽毛', Feather],
        ['egg', '蛋', Egg],
    ] },
    { name: '建筑', icons: [
        ['building', '楼宇', Building], ['building-2', '办公楼', Building2], ['factory', '工厂', Factory],
        ['warehouse', '仓库', Warehouse], ['hotel', '酒店', Hotel], ['hospital', '医院', Hospital], ['school', '学校', School],
        ['church', '教堂', Church], ['landmark', '政府机构', Landmark], ['castle', '城堡', Castle], ['house', '住宅', House],
        ['store', '商店', Store], ['tent', '帐篷', Tent], ['construction', '施工', Construction],
    ] },
    { name: '图表', icons: [
        ['chart-bar', '条形图', ChartBar], ['chart-column', '柱状图', ChartColumn], ['chart-line', '折线图', ChartLine],
        ['chart-area', '面积图', ChartArea], ['chart-pie', '饼图', ChartPie], ['chart-scatter', '散点图', ChartScatter],
        ['chart-combined', '组合图', ChartNoAxesCombined], ['chart-candlestick', 'K线图', ChartCandlestick],
        ['chart-gantt', '甘特图', ChartGantt], ['gauge', '仪表盘', Gauge], ['activity', '波动', Activity], ['sigma', '求和', Sigma],
    ] },
    { name: '货币金融', icons: [
        ['dollar-sign', '美元', DollarSign], ['japanese-yen', '人民币/日元', JapaneseYen], ['euro', '欧元', Euro],
        ['pound-sterling', '英镑', PoundSterling], ['bitcoin', '比特币', Bitcoin], ['coins', '硬币', Coins], ['banknote', '纸币', Banknote],
        ['wallet', '钱包', Wallet], ['credit-card', '银行卡', CreditCard], ['piggy-bank', '储蓄', PiggyBank], ['receipt', '票据', Receipt],
        ['hand-coins', '支付', HandCoins], ['badge-dollar-sign', '收益', BadgeDollarSign], ['calculator', '计算器', Calculator],
        ['scale', '天平', Scale], ['vault', '金库', Vault], ['briefcase', '公文包', Briefcase],
    ] },
    { name: '表情', icons: [
        ['smile', '微笑', Smile], ['laugh', '大笑', Laugh], ['smile-plus', '点赞表情', SmilePlus], ['meh', '平静', Meh],
        ['frown', '难过', Frown], ['annoyed', '不满', Annoyed], ['angry', '生气', Angry], ['heart-crack', '心碎', HeartCrack],
        ['party-popper', '庆祝', PartyPopper],
    ] },
    { name: '设备', icons: [
        ['monitor', '显示器', Monitor], ['laptop', '笔记本', Laptop], ['smartphone', '手机', Smartphone], ['tablet', '平板', Tablet],
        ['server', '服务器', Server], ['database', '数据库', Database], ['hard-drive', '硬盘', HardDrive], ['cpu', '芯片', Cpu],
        ['router', '路由器', Router], ['wifi', '无线网络', Wifi], ['printer', '打印机', Printer], ['camera', '相机', Camera],
        ['cctv', '监控摄像头', Cctv], ['webcam', '摄像头', Webcam], ['keyboard', '键盘', Keyboard], ['mouse', '鼠标', Mouse],
        ['headphones', '耳机', Headphones], ['speaker', '音箱', Speaker], ['tv', '电视', Tv], ['radio', '收音机', Radio],
        ['circuit-board', '电路板', CircuitBoard], ['antenna', '天线', Antenna], ['radio-tower', '信号塔', RadioTower],
        ['satellite-dish', '卫星天线', SatelliteDish], ['bot', '机器人', Bot],
    ] },
    { name: '文件', icons: [
        ['file', '文件', File], ['file-text', '文档', FileText], ['files', '多文件', Files], ['folder', '文件夹', Folder],
        ['folder-open', '打开文件夹', FolderOpen], ['clipboard-list', '清单', ClipboardList], ['clipboard-check', '检查清单', ClipboardCheck],
        ['archive', '归档', Archive], ['file-spreadsheet', '表格', FileSpreadsheet], ['file-chart', '数据报告', FileChartColumn],
        ['file-image', '图片文件', FileImage], ['file-video', '视频文件', FileVideo], ['file-code', '代码文件', FileCode],
        ['book', '书籍', Book], ['book-open', '阅读', BookOpen], ['notebook', '笔记本', Notebook], ['newspaper', '新闻', Newspaper],
    ] },
    { name: '交通', icons: [
        ['car', '汽车', Car], ['bus', '公交', Bus], ['train-front', '列车', TrainFront], ['plane', '飞机', Plane],
        ['ship', '船舶', Ship], ['bike', '自行车', Bike], ['truck', '货车', Truck], ['forklift', '叉车', Forklift],
        ['tractor', '拖拉机', Tractor], ['ambulance', '救护车', Ambulance], ['fuel', '加油站', Fuel], ['anchor', '港口', Anchor],
        ['traffic-cone', '路锥', TrafficCone], ['circle-parking', '停车场', CircleParking],
    ] },
    { name: '地图', icons: [
        ['map', '地图', MapIcon], ['map-pin', '定位点', MapPin], ['map-pinned', '标记地图', MapPinned], ['navigation', '导航', Navigation],
        ['navigation-2', '方向', Navigation2], ['compass', '指南针', Compass], ['globe', '全球', Globe], ['route', '路线', Route],
        ['signpost', '路标', Signpost], ['milestone', '里程碑', Milestone], ['locate-fixed', '精确定位', LocateFixed],
        ['locate', '定位', Locate], ['mountain', '山脉', Mountain], ['waves', '水域', Waves], ['trees', '林地', Trees],
        ['flag', '旗帜', Flag], ['waypoints', '途经点', Waypoints],
    ] },
    { name: '功能', icons: [
        ['settings', '设置', Settings], ['cog', '齿轮', Cog], ['search', '搜索', Search], ['funnel', '筛选', Funnel], ['bell', '通知', Bell],
        ['lock', '锁定', Lock], ['lock-open', '解锁', LockOpen], ['key', '钥匙', Key], ['mail', '邮件', Mail], ['phone', '电话', Phone],
        ['message-square', '消息', MessageSquare], ['calendar', '日历', Calendar], ['clock', '时钟', Clock], ['timer', '计时', Timer],
        ['alarm-clock', '闹钟', AlarmClock], ['hourglass', '沙漏', Hourglass], ['eye', '查看', Eye], ['download', '下载', Download],
        ['upload', '上传', Upload], ['share-2', '分享', Share2], ['link', '链接', Link], ['trash-2', '删除', Trash2],
        ['check', '完成', Check], ['x', '关闭', X], ['info', '信息', Info], ['circle-alert', '提醒', CircleAlert],
        ['triangle-alert', '警告', TriangleAlert], ['power', '电源', Power], ['tag', '标签', Tag], ['qr-code', '二维码', QrCode],
        ['barcode', '条形码', Barcode], ['scan', '扫描', Scan], ['target', '目标', Target], ['crosshair', '准星', Crosshair],
        ['radar', '雷达', Radar], ['award', '奖项', Award], ['trophy', '奖杯', Trophy], ['medal', '奖牌', Medal], ['crown', '皇冠', Crown],
        ['network', '网络拓扑', Network], ['workflow', '流程', Workflow], ['brain-circuit', '智能', BrainCircuit],
        ['package', '包裹', Package], ['boxes', '库存', Boxes], ['shopping-cart', '购物车', ShoppingCart], ['shopping-bag', '购物袋', ShoppingBag],
    ] },
    { name: '手势', icons: [
        ['hand', '手掌', Hand], ['grab', '抓取', Grab], ['pointer', '指点', Pointer], ['mouse-pointer', '光标', MousePointer],
        ['mouse-pointer-click', '点击', MousePointerClick], ['thumbs-up', '点赞', ThumbsUp], ['thumbs-down', '点踩', ThumbsDown],
        ['handshake', '握手', Handshake], ['hand-heart', '爱心手势', HandHeart], ['hand-helping', '帮助', HandHelping],
        ['hand-metal', '摇滚手势', HandMetal], ['fingerprint', '指纹', Fingerprint],
    ] },
    { name: '人物', icons: [
        ['user', '人员', User], ['user-round', '人像', UserRound], ['users', '多人', Users], ['users-round', '团队', UsersRound],
        ['user-check', '已认证人员', UserCheck], ['person-standing', '站立人物', PersonStanding], ['baby', '婴儿', Baby],
        ['accessibility', '无障碍', Accessibility], ['contact', '联系人', Contact], ['id-card', '证件', IdCard],
        ['graduation-cap', '学历', GraduationCap], ['hard-hat', '安全帽', HardHat], ['scan-face', '人脸识别', ScanFace],
    ] },
    { name: '安防医疗', icons: [
        ['shield-check', '安全', ShieldCheck], ['shield-alert', '安全告警', ShieldAlert], ['siren', '警报', Siren],
        ['fire-extinguisher', '灭火器', FireExtinguisher], ['flame', '火情', Flame], ['heart-pulse', '心率', HeartPulse],
        ['stethoscope', '听诊器', Stethoscope], ['pill', '药品', Pill], ['syringe', '注射', Syringe], ['microscope', '显微镜', Microscope],
        ['flask-conical', '实验', FlaskConical], ['dna', '基因', Dna], ['atom', '原子', Atom],
    ] },
    { name: '能源工业', icons: [
        ['zap', '电力', Zap], ['battery', '电池', Battery], ['battery-charging', '充电', BatteryCharging], ['plug', '插头', Plug],
        ['lightbulb', '照明', Lightbulb], ['wrench', '扳手', Wrench], ['hammer', '锤子', Hammer], ['drill', '钻机', Drill],
        ['recycle', '回收', Recycle], ['leaf', '环保', Leaf], ['sprout', '新芽', Sprout], ['tree-pine', '松树', TreePine],
    ] },
    { name: '食物', icons: [
        ['apple', '苹果', Apple], ['cherry', '樱桃', Cherry], ['grape', '葡萄', Grape], ['carrot', '胡萝卜', Carrot],
        ['wheat', '小麦', Wheat], ['pizza', '披萨', Pizza], ['croissant', '面包', Croissant], ['cake', '蛋糕', Cake],
        ['soup', '汤', Soup], ['ice-cream-cone', '冰淇淋', IceCreamCone], ['coffee', '咖啡', Coffee], ['milk', '牛奶', Milk],
        ['beer', '啤酒', Beer], ['wine', '红酒', Wine],
    ] },
];

const ICON_BY_NAME: ReadonlyMap<string, ScreenIconEntry> = new Map(
    SCREEN_ICON_CATEGORIES.flatMap((category) => category.icons.map((entry) => [entry[0], entry] as const)),
);

export const DEFAULT_SCREEN_ICON = 'map-pin';

export function findScreenIcon(name: unknown): ScreenIconEntry | undefined {
    return typeof name === 'string' ? ICON_BY_NAME.get(name) : undefined;
}

/** Categories whose icons match the keyword by category name, Chinese label or icon name. */
export function searchScreenIcons(keyword: string): ScreenIconCategory[] {
    const needle = keyword.trim().toLowerCase();
    if (!needle) return [...SCREEN_ICON_CATEGORIES];
    return SCREEN_ICON_CATEGORIES
        .map((category) => ({
            name: category.name,
            icons: category.icons.filter(([name, label]) => `${category.name} ${label} ${name}`.toLowerCase().includes(needle)),
        }))
        .filter((category) => category.icons.length > 0);
}
