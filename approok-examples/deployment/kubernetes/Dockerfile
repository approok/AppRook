ARG BASE_IMAGE
FROM ${BASE_IMAGE}

USER 0
RUN java -version 2>&1 | grep -Eq 'version "21([."]|$)' \
    && java --list-modules | grep -Eq '^jdk.httpserver(@|$)' \
    && command -v curl \
    && mkdir -p /opt/approok/lib /etc/approok/config /etc/approok/tls /var/approok \
    && chown 10001:10001 /var/approok

COPY lib/ /opt/approok/lib/
COPY entrypoint.sh /opt/approok/entrypoint.sh
COPY probe.sh /opt/approok/probe.sh
RUN chmod 0555 /opt/approok/entrypoint.sh /opt/approok/probe.sh

USER 10001:10001
WORKDIR /var/approok
ENTRYPOINT ["/opt/approok/entrypoint.sh"]
