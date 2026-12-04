package com.approok.web.config;

import java.io.Serializable;
import java.util.List;
import java.util.Set;

/**
 * Proxy debug logging configuration for GatewayApp.
 *
 * This is intended for burst / incident diagnostics. Keep it OFF by default.
 * It is deserialized from JSON (through Json.decodeValue).
 */
public class ProxyDebugConfig implements Serializable {

    /** Creates a proxy debug configuration with its default settings. */
    public ProxyDebugConfig() {
    }

  private static final long serialVersionUID = 1L;

  /** Master switch. */
  private boolean enabled = false;

  /** Sampling rate in [0.0, 1.0]. 1.0 logs all matched requests. */
  private double sampleRate = 0.0;

  /** Optional path prefixes to include (e.g. ["/auth", "/api"]). Empty => all paths. */
  private List<String> pathPrefixes;

  /** Optional HTTP methods to include (e.g. ["POST","GET"]). Empty => all. */
  private Set<String> methods;

  /** Whether to log request headers (sanitized). */
  private boolean logHeaders = false;

  /** Max header value length when logHeaders=true. */
  private int maxHeaderValueLen = 128;

  /** {@return whether this proxy debug configuration is enabled} */
  public boolean isEnabled() {
    return enabled;
  }

  /**
   * Sets the enabled.
   *
   * @param enabled new enabled
   */
  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  /** {@return the sample rate} */
  public double getSampleRate() {
    return sampleRate;
  }

  /**
   * Sets the sample rate.
   *
   * @param sampleRate new sample rate
   */
  public void setSampleRate(double sampleRate) {
    this.sampleRate = sampleRate;
  }

  /** {@return the path prefixes} */
  public List<String> getPathPrefixes() {
    return pathPrefixes;
  }

  /**
   * Sets the path prefixes.
   *
   * @param pathPrefixes new path prefixes
   */
  public void setPathPrefixes(List<String> pathPrefixes) {
    this.pathPrefixes = pathPrefixes;
  }

  /** {@return the methods} */
  public Set<String> getMethods() {
    return methods;
  }

  /**
   * Sets the methods.
   *
   * @param methods new methods
   */
  public void setMethods(Set<String> methods) {
    this.methods = methods;
  }

  /** {@return whether log headers is set} */
  public boolean isLogHeaders() {
    return logHeaders;
  }

  /**
   * Sets the log headers.
   *
   * @param logHeaders new log headers
   */
  public void setLogHeaders(boolean logHeaders) {
    this.logHeaders = logHeaders;
  }

  /** {@return the maximum header value len} */
  public int getMaxHeaderValueLen() {
    return maxHeaderValueLen;
  }

  /**
   * Sets the maximum header value len.
   *
   * @param maxHeaderValueLen new maximum header value len
   */
  public void setMaxHeaderValueLen(int maxHeaderValueLen) {
    this.maxHeaderValueLen = maxHeaderValueLen;
  }

  /** {@return the disabled} */
  public static ProxyDebugConfig disabled() {
    return new ProxyDebugConfig();
  }
}
