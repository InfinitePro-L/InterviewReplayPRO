package com.interviewreplay.common;

public enum GradInterviewSubtype {
    COLLEGE_UNIFIED("学院统一面试"),
    MENTOR_PRIVATE("导师单独面试"),
    OTHER("其他"),
    UNKNOWN("未知");

    private final String label;

    GradInterviewSubtype(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static GradInterviewSubtype orDefault(GradInterviewSubtype subtype) {
        return subtype == null ? UNKNOWN : subtype;
    }
}
