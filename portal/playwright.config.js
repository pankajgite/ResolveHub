import { defineConfig } from '@playwright/test'

export default defineConfig({
  testDir: './tests',
  workers: 1,
  expect: { timeout: 15000 },
  timeout: 120000,
  use: { baseURL: 'http://127.0.0.1:5195', channel: 'chrome' },
  globalSetup: './tests/preview.js',
})
