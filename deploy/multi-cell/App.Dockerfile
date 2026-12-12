ARG JRE_IMAGE=eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c
FROM ${JRE_IMAGE}
WORKDIR /opt/bzn
COPY cell/ cell/
COPY gateway/ gateway/
COPY identity/ identity/
COPY test-games.jar examples/test-games.jar
