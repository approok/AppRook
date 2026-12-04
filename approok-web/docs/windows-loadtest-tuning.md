# Windows load-test (JMeter) tuning notes

This gateway is often load-tested on a single Windows host where **JMeter + Gateway + Upstream services** all run on the same machine and use loopback (`127.0.0.1`). In that setup, Windows can hit ephemeral port / `TIME_WAIT` pressure and you may see:

- `Address already in use: getsockopt` during connect()
- `TIME_WAIT` steadily increasing (e.g. 18k, 50k, 150k)

## 1) What we observed

On a typical Windows default configuration:

- Ephemeral port range starts at **49152**
- Number of ephemeral ports is **16384**

You can check it with:

```cmd
netsh int ipv4 show dynamicport tcp
```

If `TcpTimedWaitDelay` is not configured, Windows uses its default TIME_WAIT duration.

## 2) Why it happens

Even if upstream pooling works, **downstream connections** (JMeter → Gateway) can still create a lot of short-lived TCP connections.

On loopback, this means:

- many `127.0.0.1:ephemeral -> 127.0.0.1:2053` sockets in `TIME_WAIT`
- once ephemeral ports are exhausted, new connections fail with `Address already in use`

## 3) Safer test-environment OS tuning options

> Only apply these on **test machines**. Changing these system-wide affects networking behavior.

### Option A — Increase ephemeral port range

This increases the number of ephemeral ports available.

```cmd
netsh int ipv4 set dynamicport tcp start=10000 num=55535
```

Verify:

```cmd
netsh int ipv4 show dynamicport tcp
```

### Option B — Reduce TIME_WAIT duration

This reduces how long closed sockets remain in `TIME_WAIT`.

Example: 30 seconds.

```cmd
reg add "HKLM\SYSTEM\CurrentControlSet\Services\Tcpip\Parameters" /v TcpTimedWaitDelay /t REG_DWORD /d 30 /f
```

### Option C — Increase MaxUserPort (legacy, still useful for some setups)

```cmd
reg add "HKLM\SYSTEM\CurrentControlSet\Services\Tcpip\Parameters" /v MaxUserPort /t REG_DWORD /d 65534 /f
```

### Reboot required

Registry changes typically require a reboot to take full effect.

## 4) App-side mitigations implemented

In `HttpProxyClientPool` we apply backpressure when Windows reports port exhaustion ("Address already in use: getsockopt"):

- limit simultaneous in-flight connects per endpoint
- re-queue acquires briefly instead of failing immediately

This reduces connect storms and makes the system degrade more gracefully.

## 5) Quick counter commands

Count TIME_WAIT:

```cmd
netstat -an -p tcp | findstr "TIME_WAIT" | find /c "TIME_WAIT"
```

Count TIME_WAIT on loopback:

```cmd
netstat -an -p tcp | findstr "TIME_WAIT" | findstr "127.0.0.1" | find /c "TIME_WAIT"
```

Count TIME_WAIT to the gateway port:

```cmd
netstat -an -p tcp | findstr "TIME_WAIT" | findstr ":2053" | find /c "TIME_WAIT"
```
