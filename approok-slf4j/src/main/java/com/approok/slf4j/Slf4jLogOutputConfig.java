package com.approok.slf4j;

import java.util.List;

import com.approok.core.log.LogOutputConfig;
import com.approok.core.type.LogLevel;

/** Controls which AppRook levels are sent to SLF4J. */
public final class Slf4jLogOutputConfig implements LogOutputConfig {

    /** Creates output settings with the standard SLF4J defaults. */
    public Slf4jLogOutputConfig() {
    }
    private static final List<LogLevel> ALL_LEVELS = List.copyOf(LogLevel.getAll());
    private volatile List<LogLevel> levels = ALL_LEVELS;
    private volatile boolean consolePrintEnabled;

    @Override
    public List<LogLevel> getLogLevels() {
        return levels;
    }

    @Override
    public void setLogLevels(List<LogLevel> levels) {
        this.levels = levels == null ? ALL_LEVELS : List.copyOf(levels);
    }

    @Override
    public boolean consolePrintEnabled() {
        return consolePrintEnabled;
    }

    @Override
    public void setEnableConsolePrint(boolean enabled) {
        consolePrintEnabled = enabled;
    }

    @Override
    public String getType() {
        return "SLF4J";
    }
}
