# Image diễn tập S5: Temurin 25 JRE + CellDrill (lib do `gradlew :server:services:wallet:drillDist` tạo).
# Dựng bằng `cell.sh drill-image`; nạp thẳng vào node control-plane của kind, không đẩy lên registry.
ARG JRE_IMAGE
FROM ${JRE_IMAGE}
# JAR ở thư mục dùng chung có thể chỉ đọc được bởi chủ sở hữu hoặc nhóm trên host.
COPY --chown=65532:65532 lib/ /app/lib/
USER 65532:65532
ENTRYPOINT ["java", "-Xmx768m", "-XX:+UseZGC", "-cp", "/app/lib/*", "bzn.wallet.pg.CellDrill"]
