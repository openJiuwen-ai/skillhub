/*
 * @Date: 2025-04-22 11:16:40
 * @FilePath: \ai-scenario-web\tailwind.config.js
 * @Description: 
 */
/** @type {import('tailwindcss').Config} */
export default {
  content: [
    "./index.html",
    "./src/**/*.{vue,js}",
  ],
  theme: {
    extend: {
      colors: {
        // 颜色和@core-color保持一致
        'blue': '#336CFB',
        'link': '#1890ff',
        'green': '#009B0A',
        'red': '#F44336',
        'purple': '#7e5bef',
        'pink': '#ff49db',
        'orange': '#ff7849',
        'yellow': '#ffc82c',
        'gray-dark': '#273444',
        'gray': '#8492a6',
        'gray-light': '#d3dce6',
        'white': '#ffffff'
      },
    },
  },
  plugins: [],
}

