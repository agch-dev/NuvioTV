package com.nuvio.tv.domain.model

/**
 * Orders a Person page's credits newest first by release / first-air date.
 * Dates are ISO "YYYY-MM-DD" (or a bare year), so string order is date order.
 * Undated credits go last; ties keep their incoming order (the sort is stable).
 */
fun List<MetaPreview>.newestFirst(): List<MetaPreview> =
    sortedWith(
        compareBy<MetaPreview> { it.creditDate() == null }
            .thenByDescending { it.creditDate() }
    )

private fun MetaPreview.creditDate(): String? =
    released?.trim()?.takeIf { it.isNotEmpty() }
        ?: releaseInfo?.trim()?.takeIf { it.isNotEmpty() }
