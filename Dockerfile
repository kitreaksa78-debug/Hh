# Build stage
FROM node:26-alpine AS build
RUN echo "os-refresh 2026-12-10" && apk upgrade --no-cache
WORKDIR /app
COPY package.json package-lock.json* ./
RUN npm install --no-audit --no-fund
COPY . .
RUN npm run build

# Runtime stage
FROM node:26-alpine
RUN echo "os-refresh 2026-12-10" && apk upgrade --no-cache
ENV NODE_ENV=production
ENV PORT=3000
WORKDIR /app
COPY --from=build /app/dist ./dist
COPY server.js ./server.js
USER node
EXPOSE 3000
CMD ["node", "server.js"]
