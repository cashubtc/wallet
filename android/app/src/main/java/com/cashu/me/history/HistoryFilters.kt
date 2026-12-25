package com.cashu.me.history

/** Menu labels, also spoken as the filter control's state (iOS `FilterMode.label`). */
enum class HistoryFilter(val label: String) {
    All("All transactions"),
    Pending("Pending only"),
    Completed("Completed only"),
}
