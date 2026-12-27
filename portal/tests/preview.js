import { preview } from 'vite'

export default async function startPreview() {
  const server = await preview({
    preview: { host: '127.0.0.1', port: 5195, strictPort: true, proxy: {} },
  })
  return async () => { await server.close() }
}
