import { fileURLToPath, URL } from 'node:url'
import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import { getEnvConfig } from './env.config.js'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd())
  const config = getEnvConfig(env)

  return {
    base: config.base,
    resolve: {
      alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) }
    },
    css: {
      preprocessorOptions: {
        less: {
          charset: false,
          additionalData: '@import (reference) "@/assets/css/base.less";'
        }
      }
    },
    build: {
      minify: 'terser',
      terserOptions: {
        compress: env.VITE_APP_CONSOLE?.toLowerCase() === 'false'
          ? { drop_console: true, drop_debugger: true }
          : {}
      },
      rollupOptions: {
        output: {
          chunkFileNames: 'assets/[name].[hash].js',
          entryFileNames: 'assets/[name].[hash].js',
          assetFileNames: 'assets/[name].[hash][extname]'
        }
      }
    },
    server: {
      host: '0.0.0.0',
      port: config.port,
      proxy: config.isProxyEnabled && config.apiTarget && config.apiBase
        ? {
            [config.apiBase]: {
              target: config.apiTarget,
              changeOrigin: true
            }
          }
        : {}
    },
    plugins: [vue()]
  }
})
