package com.interviewreplay.common;

public enum DegreeType {
    ACADEMIC_MASTER("学硕"),
    PROFESSIONAL_MASTER("专硕"),
    DIRECT_PHD("直博"),
    UNDECIDED("未确定");

    private final String label;

    DegreeType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static DegreeType orDefault(DegreeType type) {
        return type == null ? UNDECIDED : type;
    }
}
