# Lab SNMP agent (net-snmp). Built locally from Debian packages — no third-party SNMP image.
FROM debian:12-slim
RUN apt-get update \
 && apt-get install -y --no-install-recommends snmpd iproute2 iputils-ping \
 && rm -rf /var/lib/apt/lists/*
COPY entrypoint.sh /entrypoint.sh
# strip CR in case the file was checked out with Windows line endings
RUN sed -i 's/\r$//' /entrypoint.sh && chmod +x /entrypoint.sh
EXPOSE 161/udp
ENTRYPOINT ["/entrypoint.sh"]
