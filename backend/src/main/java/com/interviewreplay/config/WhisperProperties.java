package com.interviewreplay.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties("interview-replay.whisper")
public class WhisperProperties {
    private String baseUrl;
}
