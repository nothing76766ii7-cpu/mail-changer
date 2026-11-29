package com.app.mailchanger.data.model

/** Terminal state of one account run. */
enum class ResultStatus {
    OK,
    TWO_FA_SKIP,
    TWO_FA_FAIL,
    AUTH_FAIL,
    TWO_FA_REMOVE_FAIL,
    MAIL_CHANGE_PENDING,
    MAIL_CHANGE_FAIL,
    PARSE_ERROR,
    RATE_LIMITED,
    CONFIRM_FAIL
}

data class AccountResult(
    val account: Account,
    val status: ResultStatus,
    val newEmail: String? = null,
    val detail: String? = null,
    val timestamp: Long = System.currentTimeMillis()
) {
    val isFailure: Boolean
        get() = status in setOf(
            ResultStatus.AUTH_FAIL,
            ResultStatus.TWO_FA_FAIL,
            ResultStatus.TWO_FA_REMOVE_FAIL,
            ResultStatus.MAIL_CHANGE_FAIL,
            ResultStatus.CONFIRM_FAIL,
            ResultStatus.PARSE_ERROR,
            ResultStatus.RATE_LIMITED
        )
}
