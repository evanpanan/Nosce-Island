# Island 高级权益与 Nosce 对接

基础行情和自选无需 Island 登录。Nosce Plus 和 Pro 会员均可在「设置 → 高级权益」使用已有 Telegram 账号登录 Nosce 并绑定设备。两个档位享受相同的 Island 高级权益，会员校验和同步由 Nosce 的 Railway 服务负责。独立买断用户从网站获得随机兑换码，可在 Mac 或 Android 激活。iOS 保留已验证的 StoreKit 购买和恢复入口。每个 Nosce 账号或独立买断订单最多激活四个安装，同一安装重试不占额外名额。用户可以从已激活的设备移除旧安装。Apple 历史购买独立计算，会员到期或买断退款不会撤销仍有效的 Apple 权益。

## 新版设备登录

新版 Mac、Android 和 iOS 直接请求 https://www.nosce.xyz/api/island/device 。设备独立生成 32 字节随机密钥，Apple 客户端存入钥匙串，Android 存入禁止备份的应用私有存储。用设备凭证发起 /start，用户在浏览器完成 Telegram 登录并确认后，由同一设备请求 /finish。Nosce Railway 每次核对会员记录，设备授权最长一小时，到期前可自动更新。设备密钥不能用于 Nosce 交易。旧版设备记录保留，更新后请重新绑定。以下跨服务回调仅用于旧版。

## 旧版生产连接

- Island 的 Vercel 生产环境将 `NOSCE_ISLAND_LINK_URL` 设为 `https://www.nosce.xyz/api/island/link`。
- Nosce 的 Railway 生产服务将 `NOSCE_ISLAND_API_ORIGIN` 设为 `https://island.nosce.xyz`，并把回调发到 `/internal/benefits/nosce`。
- 在两边各自的环境变量管理中设置同一个至少 32 字符的 `NOSCE_ISLAND_BRIDGE_KEY`。独立买断使用不同的密钥。

[Nosce 会员 API](https://github.com/evanpanan/nosce-engine/blob/main/docs/island-membership-api.md)

## 登录与会员同步

1. 一个 HTTPS 登录入口，填入 Island 服务端环境变量 `NOSCE_ISLAND_LINK_URL`。Island 会传入十分钟有效的随机 `state` 和设备名称。Nosce 使用现有 Telegram 登录，向用户显示设备名称并确认绑定，然后从可信的服务器调用 Island。登录页不要把 `state` 写入分析事件或传给第三方。
2. 一个稳定、不随 Telegram 用户名变化的 Nosce 账号标识，以及有效的 `pro` 或 `plus` 档位和到期时间。验证后由 Nosce 服务端发送下方请求。Island 不需要 Telegram Bot Token、邮箱或用户填入的 Telegram ID。
3. 会员续费、换档、取消或退款时向同一接口发送更新。`revision` 必须按账号递增。取消自动续费但会员仍有效时，继续发当前档位和有效截止时间；权益终止时发 `tier: null`。定期续期同步可以避免临时传输失败造成错误到期。
4. 端到端验收使用已授权的有效 Plus、Pro 账号与普通账号，并验证到期后权益撤销。会员展示名称由 Nosce 提供，不能从内部 tier 编号推断。

`POST /internal/benefits/nosce` 要求 `Authorization: Bearer <NOSCE_ISLAND_BRIDGE_KEY>`。首次配对传 `state`。后续会员状态更新省略 `state`。

```json
{
  "subject": "stable-nosce-account-id",
  "tier": "pro",
  "valid_until": 1800000000,
  "revision": 27,
  "state": "opaque-state-from-island"
}
```

状态已用、过期或者已确认其他账号时，接口可能返回 `410`。Nosce 确认成功后提示回到 Island，App 使用发起登录的安装凭证查询并绑定，对话不需要在回调地址中传递登录凭据。

## 支付方需要提供

网站目前使用模拟支付。支付平台确定后，需接入平台的真实结账、服务端验证订单事件、回执页和邮件找回。平台回调经验证后，由可信的收单服务调用 `POST /internal/benefits/payment`，使用与主站分开的 `Authorization: Bearer <ISLAND_PAYMENT_BRIDGE_KEY>`。

```json
{
  "reference": "provider:confirmed-order-id",
  "revision": 1,
  "status": "paid",
  "amount_cents": 3000,
  "currency": "USD"
}
```

`paid` 返回同一个随机兑换码，重试不会创建新名额。退款发送同一订单号、较高 revision 和 `refunded`。结账流程要把兑换码只返回给该订单的买家；收据邮箱只用于找回。测试确认和未验证的订单不得调用此接口。

## 验收和发布

- 真实 Telegram 登录成功、无会员、会员过期、退款与重复回调。
- 同一安装重复激活、四台设备激活、第五台被拒绝、移除后激活新设备、退出 Nosce 后 Apple 权益仍可恢复。
- Mac 使用 GitHub Actions 的 Universal DMG，Android 使用原有发布签名。iOS 提交前复核 App Review 3.1.1、3.1.3(b) 和 4.8，确认购买和登录配置，并提供审核用测试账户。
- 商业化密钥仅在两端的服务端通过密钥管理配置。官网通过 `/api/public/benefits` 获取是否已连接，默认不开放真实登录和发码。
