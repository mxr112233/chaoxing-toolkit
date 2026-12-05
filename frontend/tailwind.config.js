import daisyui from 'daisyui'

/**
 * PCL 风格的设计令牌集中在这里。
 *
 * 换主色、调圆角只改 daisyui 的 pcl 主题即可，页面里只写语义类名（bg-base-100、btn、card），
 * 不写具体色值——这样以后想换皮不用满仓库找颜色。
 *
 * 观感取向：冷蓝主色、大圆角、极浅的分层底色。PCL 那种启动器的质感来自
 * 圆润的卡片和克制的边框，不是渐变和阴影堆叠。
 */
/** @type {import('tailwindcss').Config} */
export default {
  content: ['./index.html', './src/**/*.{vue,ts}'],
  theme: {
    extend: {
      fontFamily: {
        sans: ['"PingFang SC"', '"Microsoft YaHei"', '"Hiragino Sans GB"', 'system-ui', 'sans-serif'],
      },
    },
  },
  plugins: [daisyui],
  daisyui: {
    logs: false,
    themes: [
      {
        pcl: {
          primary: '#3B82F6',
          'primary-content': '#ffffff',
          secondary: '#60A5FA',
          'secondary-content': '#0F172A',
          accent: '#2563EB',
          'accent-content': '#ffffff',
          neutral: '#0F172A',
          'neutral-content': '#F8FAFC',
          'base-100': '#FFFFFF',
          'base-200': '#F4F7FB',
          'base-300': '#E2E8F0',
          'base-content': '#0F172A',
          info: '#3B82F6',
          success: '#22C55E',
          warning: '#F59E0B',
          error: '#EF4444',
          '--rounded-box': '1rem',
          '--rounded-btn': '0.625rem',
          '--rounded-badge': '0.5rem',
          '--border-btn': '1px',
          '--animation-btn': '0.15s',
        },
      },
    ],
  },
}
