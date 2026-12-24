package com.interviewreplay.common;

public enum RecruitmentType {
    DAILY_INTERN("日常实习"),
    SUMMER_INTERN("暑期实习"),
    CAMPUS("校招"),
    SOCIAL("社招"),
    OTHER("其他"),
    UNKNOWN("未确定");

    private final String label;

    RecruitmentType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static RecruitmentType orDefault(RecruitmentType type) {
        return type == null ? UNKNOWN : type;
    }
}
