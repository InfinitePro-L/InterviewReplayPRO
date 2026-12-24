package com.interviewreplay.common;

public enum AdmissionStage {
    EARLY_CONTACT("提前套磁"),
    SUMMER_CAMP("夏令营"),
    PRE_ADMISSION("预推免"),
    FORMAL_ADMISSION("九推"),
    OTHER("其他"),
    UNKNOWN("未确定");

    private final String label;

    AdmissionStage(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static AdmissionStage orDefault(AdmissionStage stage) {
        return stage == null ? UNKNOWN : stage;
    }
}
