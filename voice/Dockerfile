# The bot that records the voice chat. Inside the container it listens on all addresses, so publish the port for this machine only:
# docker run -d --restart unless-stopped -e DISCORD_TOKEN -e VOICE_CHANNEL=... -p 127.0.0.1:8765:8765 record-on-death-voice
FROM node:24-bookworm-slim@sha256:57701ab7c5e907b8a28c043c4ae5dad66156fc2016bc05602f07d688cf2c0202
WORKDIR /opt/voice
COPY package.json package-lock.json ./
RUN npm ci --omit=dev --no-audit --no-fund && npm cache clean --force
COPY src/ src/
USER node
ENV NODE_ENV=production VOICE_HOST=0.0.0.0
EXPOSE 8765
CMD ["node", "src/main.js"]
