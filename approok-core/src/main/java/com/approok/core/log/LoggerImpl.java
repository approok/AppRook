package com.approok.core.log;

import com.approok.core.log.audit.AuditLog;
import com.approok.core.type.LogLevel;

import java.util.ArrayList;

import com.approok.core.type.AuditType;


/** Default logger implementation for an AppRook context. */
public class LoggerImpl extends AbstractLogger {

    private ProcessLog processLog;
    private Logger auditLogger;

    /** Creates a logger with default field values. */
    public LoggerImpl() {
        logOutputProviders(new ArrayList<>());
        setProcessLog(new ProcessLog(null, 0));
    }

    @Override
    public Log warn(String message) {
        return writeToAllProviders(LogLevel.WARNING, message, null);
    }

    @Override
    public Log error(Throwable cause) {
        return writeToAllProviders(LogLevel.ERROR, cause.getMessage(), null);
    }

    @Override
    public Log error(String message) {
        return writeToAllProviders(LogLevel.ERROR, message, null);
    }

    @Override
    public Log info(String message) {
        return writeToAllProviders(LogLevel.INFO, message, null);
    }

    @Override
    public Log trace(String trackingId, Throwable cause, LogLevel logLevel) {
        return writeToAllProviders(logLevel, cause.getMessage(), trackingId);
    }

    @Override
    public Log trace(String trackingId, String message, LogLevel logLevel) {
        return writeToAllProviders(logLevel, message, trackingId);
    }

    @Override
    public Log debug(String trackingId, Throwable cause, LogLevel logLevel) {
        return writeToAllProviders(logLevel, cause.getMessage(), trackingId);
    }

    @Override
    public Log debug(String trackingId, String message, LogLevel logLevel) {
        return writeToAllProviders(logLevel, message, trackingId);
    }

    @Override
    public Log debug(String trackingId, Throwable cause) {
        return writeToAllProviders(LogLevel.DEBUG, cause.getMessage(), trackingId);
    }

    @Override
    public Log debug(String trackingId, String message) {
        return writeToAllProviders(LogLevel.DEBUG, message, trackingId);
    }

    @Override
    public Log debug(Throwable cause, LogLevel logLevel) {
        return writeToAllProviders(logLevel, cause.getMessage(), null);
    }

    @Override
    public Log debug(String message, LogLevel logLevel) {
        return writeToAllProviders(logLevel, message, null);
    }

    @Override
    public Log debug(Throwable cause) {
        return writeToAllProviders(LogLevel.DEBUG, cause.getMessage(), null);
    }

    @Override
    public Log debug(String message) {
        return writeToAllProviders(LogLevel.DEBUG, message, null);
    }

    @Override
    public Log audit(String trackingId, AuditType auditType) {
        return auditLogger().log(new AuditLog(trackingId, auditType));
    }

    @Override
    public ProcessLog getProcessLog() {
        if (processLog == null) {
            setProcessLog(new ProcessLog("", 0));
        }
        return processLog;
    }

    @Override
    public void setProcessLog(ProcessLog processLog) {
        this.processLog = processLog;
    }

    @Override
    public ProcessLog createProcess(String message, int length) {
        getProcessLog().setMessage(message);
        processLog.setLength(length);
        return processLog;
    }

    @Override
    public Logger auditLogger(Logger auditLogger) {
        this.auditLogger = auditLogger;
        return this;
    }

    @Override
    public Logger auditLogger() {
        return this.auditLogger;
    }


}
