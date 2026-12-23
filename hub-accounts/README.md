# hub-accounts — 统一账号服务（多账号申请开通规划 · 已按 2026-12-18 修订版瘦身）

> 对应 `roadmap/v1.6-agent/多账号申请开通规划.md` 第一期：
> 统一登录只做账号体系与申请审批：登录只返回会话 + brandConfig + features，不下发各板块 token。
> 朋友申请开通为第二期，本期不做（仅预留多账号字段）。

## 目录

| 文件 | 说明 |
|---|---|
| `server.py` | 参考实现：账号库 / 申请审批 / 审计 / 登录限流（Python 标准库，无外部依赖） |
| `tests/test_hub_accounts.py` | 单元测试（加密回环、密码校验、锁定、审批异步任务、隐私/凭据） |

## 核心设计

- **账号库**：`accounts`（username、passwordSalt、passwordHash、failedAttempts、lockoutUntilEpoch）；
  本期只建管理员账号 `LiuKoushui`。
- **服务端内部凭据** `serviceCredentials`：仅服务端开通流程内部使用（AI key 邮件下发、租户 token），
  **不随登录下发**，也不提供 HTTP 吊销/续期管理接口；旧 `bindings` 信封在加载时整块清理。
- **token 加密**：`HUB_ACCOUNTS_MASTER_KEY` 环境变量注入 32 字节密钥（base64），
  与数据文件分离，不入库、不入仓库。实现为 HMAC-SHA256 keystream + HMAC-SHA256 tag 的 AEAD 语义封装。
- **主密码**：只存 PBKDF2-HMAC-SHA256 派生后的 verifier（带随机 salt），不存明文。
- **接口**：`POST /api/hub-accounts/login`（账号密码 → 会话 + brandConfig + features）、
  `POST /api/hub-accounts/todo/login`（待办板块内登录 → 收窄 tk_）、
  `GET /api/hub-accounts/health`。TLS 由外层 OpenResty 终结（见 `nginx/`），
  请求签名 `X-Hub-Signature: HMAC-SHA256(body)`（`HUB_ACCOUNTS_SIGNING_SECRET`）、限流与登录审计在 `server.py` 内。
- **App 侧约定**：统一登录只保存会话；各板块在本机独立登录（待办/日记/博客页内表单），
  凭据落本机 Keystore；连续输错锁定（5 次 / 300 秒）。

## 运行

```bash
export HUB_ACCOUNTS_MASTER_KEY="$(python3 -c 'import base64,os;print(base64.b64encode(os.urandom(32)).decode())')"
export HUB_ACCOUNTS_ADMIN_TOKEN="...admin-token..."
export HUB_ACCOUNTS_SIGNING_SECRET="...signing-secret..."
python3 hub-accounts/server.py --host 127.0.0.1 --port 8787 --data-file /data/hub-accounts/accounts.json
python3 -m unittest discover -s hub-accounts/tests -v
```

## 状态

- [x] 参考实现与单测（本目录）
- [ ] 部署（独立容器或 Magpie 模块）与 OpenResty 站点接入
- [ ] Android `HubAuthViewModel` / `UnifiedLoginScreen` 接 server 拉取
- [ ] 现有 token 迁入登记、轮换吊销
