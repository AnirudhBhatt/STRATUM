package com.stratum.transaction.domain;

import com.stratum.common.error.ErrorCode;
import com.stratum.common.error.StratumException;

public class IllegalStateTransitionException extends StratumException {

    public IllegalStateTransitionException(String reference, TransactionStatus from, TransactionStatus to) {
        super(ErrorCode.ILLEGAL_STATE_TRANSITION,
                "Transaction " + reference + " cannot move from " + from + " to " + to
                        + (from.isTerminal() ? " because " + from + " is final" : "; allowed: " + from.allowedTargets()));
    }
}
