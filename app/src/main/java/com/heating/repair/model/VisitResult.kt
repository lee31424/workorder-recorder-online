package com.heating.repair.model

/** 完成工单时选择的处理结果 */
enum class VisitResult(val label: String) {
    NORMAL("温度正常"),
    FILTER_BLOCKED("滤网堵塞"),
    HYDRAULIC_IMBALANCE("水力不平衡"),
    CUSTOM("自定义");

    companion object {
        fun fromName(name: String?): VisitResult? =
            entries.firstOrNull { it.name == name }
    }
}
