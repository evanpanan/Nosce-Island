# Island 高级权益与 Nosce 对接

基础行情和自选无需登录。确认好友邀请和申请高级权益需在 Island 的「设置 → 高级权益」通过 Telegram 登录。官网与客户端已停止独立购买和兑换，保留历史已激活记录、退款处理和 Apple 恢复入口。

## 新版设备登录

Mac、Android 和 iOS 请求 https://www.nosce.xyz/api/island/device 。设备生成 32 字节随机密钥，Mac 存于仅本用户可读写的应用目录，iOS 存于钥匙串，Android 存于禁止备份的应用私有存储。登录和邀请使用同一安装凭证。客户端请求 `/start`，用户通过 Telegram 或扫码核对确认，原设备请求 `/finish`，以后通过 GET 查询。

- Nosce Pro / Plus 有效期间登录，账号永久获得最多四台同时激活的名额。到期后仍可登录。先移除旧设备再换新设备。
- 「设置 → 高级权益 → 邀请好友」对未登录、已登录、已解锁及会员账号开放，和「填写好友邀请码」分开。登录后用设备凭证和当前绑定 id 按需请求 POST `/invitations`，展示二维码和可复制的分享链接。优先解锁本机，其次显示其他待解锁设备或官网预留码。没有可用码时仅分享下载链接，不再发送已使用的码，也不增加会员设备名额。
- 普通账号在需解锁的设备上分享 `https://island.nosce.xyz/invite?invite=<inviteCode>`。好友安装后从邀请页点击「打开 Island」唤起 `nosceisland://invite/<inviteCode>`，也可手动填码。好友需要在首次打开后 24 小时内关联邀请码并用 Telegram 登录，已有 Nosce 账号但首次使用 Island 的用户也可接受邀请。其他设备需分别邀请。
- 客户端首次启动在 `/open` 登记，未登录带码提交仅暂存，返回 pending。/finish 或已登录后补填由服务端校验，只有 accepted 表示成功。每个 Telegram 账号和设备各限一次，不能邀请自己，同码重试不重复授予。奖励绑定发起账号与安装凭证，删除凭证或重装可能需重新邀请。登录或提交邀请时发送 Island 专用的单向设备摘要，用于重装去重（Mac 取平台 UUID，Android 取应用签名及用户范围内的 Android ID，iOS 取设备钥匙串随机密钥）。不上传原始硬件标识。摘要不构成硬件证明。
- `lifetime` 表示长期资格，`accessUntil` 是短期本地使用期限。客户端定期续期，离线超过期限需联网校验。保留未登录的行情功能。

## 旧版生产连接

- Island 的 Vercel 生产环境将 `NOSCE_ISLAND_LINK_URL` 设为 `https://www.nosce.xyz/api/island/link`。
- Nosce 的 Railway 生产服务将 `NOSCE_ISLAND_API_ORIGIN` 设为 `https://island.nosce.xyz`，并把回调发到 `/internal/benefits/nosce`。
- 在两边各自的环境变量管理中设置同一个至少 32 字符的 `NOSCE_ISLAND_BRIDGE_KEY`。

[Nosce 会员 API](https://github.com/evanpanan/nosce-engine/blob/main/docs/island-membership-api.md)

## 旧版登录与会员同步（仅供维护旧客户端）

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
