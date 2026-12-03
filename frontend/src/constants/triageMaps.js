export const statusTextMap = {
  0: { text: '待支付', cls: 'warn' },
  1: { text: '已预约', cls: '' },
  2: { text: '已就诊', cls: '' },
  3: { text: '已退号', cls: 'danger' },
  4: { text: '超时关闭', cls: 'danger' }
}

export const relationTextMap = {
  SELF: '本人',
  PARENT: '父母',
  CHILD: '子女',
  SPOUSE: '配偶'
}

export function getLocationGuide(location = '') {
  if (!location) return '请沿 1 层大厅扶梯上对应楼层，按墙面蓝色指示牌前往'
  if (location.includes('2楼A区')) return '1层大厅乘扶梯上2楼，左转直行 20 米即到A区'
  if (location.includes('2楼B区')) return '1层大厅乘扶梯上2楼，左转穿过连廊即到B区'
  if (location.includes('2楼C区')) return '1层大厅乘扶梯上2楼，右转走到底即到C区'
  if (location.includes('2楼D区')) return '1层大厅乘扶梯上2楼，右转直行 30 米右侧即到D区'
  if (location.includes('3楼A区')) return '1层大厅乘直梯或扶梯上3楼，出梯口左侧即到A区'
  if (location.includes('3楼B区')) return '1层大厅乘扶梯上3楼，左转直行 40 米即到B区'
  if (location.includes('4楼')) return '请乘大厅中部医用直梯直达4楼，按通道地贴指引前往'
  if (location.includes('5楼')) return '请乘大厅中部医用直梯直达5楼，出梯后左转即到'
  return `请沿 1 层大厅扶梯或直梯前往「${location}」候诊区`
}

export const INITIAL_PRESCRIPTION_BILLS = [
  {
    id: 'RX2026120201',
    billNo: 'RX2026120201',
    kind: 'prescription',
    title: '呼吸内科门诊处方药费',
    deptName: '呼吸与危重症医学科',
    doctorName: '肖奇明',
    patientName: '张三',
    createdAt: '2026-12-02 10:15',
    fee: 68.5,
    paid: false,
    guideTip: '缴费后请前往 1 层大厅西侧「西药房 2 号窗口」凭凭条取药',
    items: [
      { name: '氨溴索口服溶液 (100ml/盒)', qty: '× 2 盒', amount: 42.0 },
      { name: '连花清瘟胶囊 (24粒/盒)', qty: '× 1 盒', amount: 26.5 }
    ]
  },
  {
    id: 'EX2026120202',
    billNo: 'EX2026120202',
    kind: 'exam',
    title: '血常规 + C反应蛋白检验费',
    deptName: '消化内科',
    doctorName: '阳惠湘',
    patientName: '张三',
    createdAt: '2026-12-02 10:40',
    fee: 55.0,
    paid: false,
    guideTip: '缴费后请前往 1 层北侧「检验科采血窗口」排队抽血',
    items: [
      { name: '血常规五分类检验', qty: '× 1 次', amount: 25.0 },
      { name: '超敏C反应蛋白(hs-CRP)', qty: '× 1 次', amount: 30.0 }
    ]
  }
]

export const LAB_REPORTS = [
  {
    id: 'LAB2026112601',
    title: '血常规 + 超敏CRP 检验报告',
    deptName: '呼吸与危重症医学科',
    doctorName: '肖奇明',
    patientName: '张三',
    reportDate: '2026-11-26 15:20',
    summaryStatus: '有 2 项轻微异常',
    hasAbnormal: true,
    items: [
      { name: '白细胞计数 (WBC)', value: '11.8 ×10⁹/L', range: '3.5 ~ 9.5', flag: 'HIGH' },
      { name: '中性粒细胞百分比', value: '78.4 %', range: '40.0 ~ 75.0', flag: 'HIGH' },
      { name: '血红蛋白 (HGB)', value: '146 g/L', range: '130 ~ 175', flag: 'NORMAL' },
      { name: '血小板计数 (PLT)', value: '235 ×10⁹/L', range: '125 ~ 350', flag: 'NORMAL' }
    ],
    aiExplain:
      '1. 白细胞（11.8）和中性粒细胞百分比（78.4%）轻度偏高，提示近期可能存在轻微细菌性或急性上呼吸道炎症反应。\n2. 血红蛋白与血小板均在正常范围内，无贫血或凝血指标异常。\n3. 建议按医嘱规律服药并多饮温水休息，若 3 天后仍持续高热请及时复诊。'
  },
  {
    id: 'LAB2026111902',
    title: '肝肾功能生化常规检查报告',
    deptName: '消化内科',
    doctorName: '阳惠湘',
    patientName: '张三',
    reportDate: '2026-11-19 11:05',
    summaryStatus: '全部指标正常',
    hasAbnormal: false,
    items: [
      { name: '丙氨酸氨基转移酶 (ALT)', value: '22 U/L', range: '9 ~ 50', flag: 'NORMAL' },
      { name: '天门冬氨酸氨基转移酶 (AST)', value: '19 U/L', range: '15 ~ 40', flag: 'NORMAL' },
      { name: '血清肌酐 (Cr)', value: '74 μmol/L', range: '57 ~ 97', flag: 'NORMAL' },
      { name: '空腹血糖 (GLU)', value: '5.12 mmol/L', range: '3.90 ~ 6.10', flag: 'NORMAL' }
    ],
    aiExplain:
      '本次肝功能（转氨酶）、肾功能（肌酐）及空腹血糖均处于正常参考区间，肝肾代谢功能正常，保持规律作息与清淡饮食即可。'
  }
]
