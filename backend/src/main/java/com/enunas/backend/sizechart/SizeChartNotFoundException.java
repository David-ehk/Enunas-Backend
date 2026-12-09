package com.enunas.backend.sizechart;

public class SizeChartNotFoundException extends RuntimeException {

    public SizeChartNotFoundException(Long id) {
        super("No size chart found with id: " + id);
    }
}
