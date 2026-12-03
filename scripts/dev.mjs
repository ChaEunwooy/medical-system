import { execSync, spawn } from 'node:child_process'
import fs from 'node:fs'
import http from 'node:http'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const rootDir = path.resolve(__dirname, '..')
const frontendDir = path.join(rootDir, 'frontend')

const children = []

function ensureWindowsService(serviceName, displayName) {
  if (process.platform !== 'win32') return
  try {
    const status = execSync(
      `powershell -NoProfile -Command "(Get-Service -Name '${serviceName}' -ErrorAction SilentlyContinue).Status"`,
      { encoding: 'utf8' }
    ).trim()
    if (status && status !== 'Running') {
      console.log(`正在启动 ${displayName}...`)
      execSync(`powershell -NoProfile -Command "Start-Service -Name '${serviceName}'"`, {
        stdio: 'inherit'
      })
    }
  } catch {
    // 忽略无权限或非服务方式部署的情况，交由后续连接检查
  }
}

function waitForBackend(url, timeoutMs = 60000) {
  const start = Date.now()
  return new Promise((resolve, reject) => {
    const check = () => {
      const req = http.get(url, (res) => {
        res.resume()
        if (res.statusCode && res.statusCode < 500) {
          resolve()
        } else if (Date.now() - start >= timeoutMs) {
          reject(new Error('后端服务启动超时'))
        } else {
          setTimeout(check, 1000)
        }
      })
      req.on('error', () => {
        if (Date.now() - start >= timeoutMs) {
          reject(new Error('后端服务启动超时'))
        } else {
          setTimeout(check, 1000)
        }
      })
      req.setTimeout(1000, () => req.destroy())
    }
    check()
  })
}

function shutdown() {
  for (const child of children) {
    if (!child.killed) {
      if (process.platform === 'win32' && child.pid) {
        try {
          execSync(`taskkill /pid ${child.pid} /T /F`, { stdio: 'ignore' })
        } catch {
          child.kill()
        }
      } else {
        child.kill('SIGTERM')
      }
    }
  }
  process.exit(0)
}

process.on('SIGINT', shutdown)
process.on('SIGTERM', shutdown)

function findOllamaExecutable() {
  if (process.platform !== 'win32') return 'ollama'
  const localAppData = process.env.LOCALAPPDATA || path.join(os.homedir(), 'AppData', 'Local')
  const defaultPath = path.join(localAppData, 'Programs', 'Ollama', 'ollama.exe')
  if (fs.existsSync(defaultPath)) return defaultPath
  return 'ollama'
}

function checkOllamaRunning() {
  return new Promise((resolve) => {
    const req = http.get('http://127.0.0.1:11434/api/tags', (res) => {
      res.resume()
      resolve(res.statusCode === 200)
    })
    req.on('error', () => resolve(false))
    req.setTimeout(1000, () => {
      req.destroy()
      resolve(false)
    })
  })
}

function warmupOllamaModel(model = 'qwen3-triage:1.7b') {
  return new Promise((resolve) => {
    const body = JSON.stringify({ model, keep_alive: '30m', messages: [] })
    const req = http.request(
      'http://127.0.0.1:11434/api/chat',
      {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Content-Length': Buffer.byteLength(body)
        }
      },
      (res) => {
        res.resume()
        resolve(res.statusCode === 200)
      }
    )
    req.on('error', () => resolve(false))
    req.setTimeout(15000, () => {
      req.destroy()
      resolve(false)
    })
    req.write(body)
    req.end()
  })
}

async function ensureOllama() {
  let running = await checkOllamaRunning()
  if (!running) {
    const ollamaBin = findOllamaExecutable()
    console.log('正在启动本地 Ollama 模型服务...')
    try {
      const ollamaProc = spawn(`"${ollamaBin}" serve`, {
        shell: true,
        stdio: 'ignore'
      })
      children.push(ollamaProc)
      for (let i = 0; i < 15; i++) {
        await new Promise((r) => setTimeout(r, 1000))
        if (await checkOllamaRunning()) {
          running = true
          break
        }
      }
    } catch {
      // 未安装 Ollama 时忽略，后端会自动降级到本地规则+ONNX引擎
    }
  }
  if (running) {
    console.log('正在预热本地模型 qwen3-triage:1.7b ...')
    const ok = await warmupOllamaModel('qwen3-triage:1.7b')
    console.log(ok ? '本地模型 qwen3-triage:1.7b 已就绪 (127.0.0.1:11434)' : '本地模型预热跳过，将由后端按需加载或降级')
  } else {
    console.log('未检测到本地 Ollama，将使用内置 ONNX+规则引擎运行')
  }
}

async function main() {
  ensureWindowsService('MySQL80', 'MySQL80')
  ensureWindowsService('Memurai', 'Redis (Memurai)')
  await ensureOllama()

  console.log('正在启动 SmartTriage 后端服务...')
  const backend = spawn('mvn spring-boot:run', {
    cwd: rootDir,
    shell: true,
    stdio: 'inherit'
  })
  children.push(backend)

  backend.on('exit', (code) => {
    if (code !== null && code !== 0) {
      console.error(`后端服务异常退出，退出码: ${code}`)
      shutdown()
    }
  })

  await waitForBackend('http://127.0.0.1:8080/api/departments')

  console.log('正在启动 SmartTriage 前端服务...')
  const frontend = spawn('npm run dev', {
    cwd: frontendDir,
    shell: true,
    stdio: 'inherit'
  })
  children.push(frontend)

  frontend.on('exit', (code) => {
    if (code !== null && code !== 0) {
      console.error(`前端服务异常退出，退出码: ${code}`)
    }
    shutdown()
  })
}

main().catch((err) => {
  console.error(err.message)
  shutdown()
})
