package com.enunas.backend.sizechart;

import com.enunas.backend.exception.ErrorCode;
import com.enunas.backend.exception.ErrorCoded;

public class SizeChartInUseException extends IllegalStateException implements ErrorCoded {

    public SizeChartInUseException(long products) {
        super("Size chart is used by " + products + " product(s)");
    }

    @Override
    public ErrorCode getErrorCode() {
        return ErrorCode.SIZE_CHART_IN_USE;
    }
}
