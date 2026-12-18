FROM debian:12-slim

ENV DEBIAN_FRONTEND=noninteractive

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        openssh-server \
        openssh-client \
        iproute2 \
        procps \
        net-tools \
        python3 \
        util-linux \
        ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && useradd -m -s /bin/bash cma \
    && echo 'cma:testlab-disabled' | chpasswd \
    && mkdir -p /run/sshd /opt/testlab

COPY sshd_config /etc/ssh/sshd_config
COPY entrypoint.sh /usr/local/bin/testlab-entrypoint
COPY tcp_hold.py /opt/testlab/tcp_hold.py
RUN chmod 0755 /usr/local/bin/testlab-entrypoint

EXPOSE 22
HEALTHCHECK --interval=2s --timeout=2s --start-period=1s --retries=30 \
    CMD ss -ltnH 'sport = :22' | grep -q .
ENTRYPOINT ["/usr/local/bin/testlab-entrypoint"]
