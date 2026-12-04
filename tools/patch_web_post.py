"""把生成好的网页再做一遍「安卓版定制」：可重复执行，幂等。

build_web.py 渲染完上游模板后会调用这里的 apply_all()。

做三件事：
1. 个性化里加「组织名称」输入框，并让网页标题跟着它走；
2. **整页删除「内网服务」**（/settings/network）——那是教室本机才有的配置，
   在遥控端露出来全是「—」，纯误导；
3. 顺带把侧边栏里没迁移的入口（文件传输 / 手机远控 / 设备管理）藏掉。
"""
from __future__ import annotations

import io
import os
import re

ORG_FIELD = """    <label class="field">
      <span>组织名称（会显示在网页标题和本机叫号屏上）</span>
      <input id="set-org-name" maxlength="24" placeholder="例如：幸福小学 三年级二班" />
    </label>
"""


def read(path: str) -> str:
    with io.open(path, encoding="utf-8") as f:
        return f.read()


def write(path: str, text: str) -> None:
    with io.open(path, "w", encoding="utf-8", newline="") as f:
        f.write(text)


# 遥控端先隐藏起来的设置页（页面保留，以后要用再把规则去掉即可）
HIDDEN_TABS = ("network", "control", "update")
HIDDEN_NEW_ONLY = ("files", "remote", "devices")


def hide_pages(out: str) -> None:
    """只**隐藏**入口，不删页面。

    这几页是教室本机侧的（端口/PIN/P2P 开关/软件升级），遥控端用不上；
    但代码留着，将来要恢复，把 local.css 里的规则删掉就行。
    同时把设置页的路由收窄成只有「个性化」，避免直接输网址进去看到空白页。
    """
    # 侧栏隐藏规则写进 local.css（每次都从固定头部重建，避免反复执行越叠越多）
    css = os.path.join(out, "static", "local.css")
    head = ("/* 由 tools/patch_web_post.py 生成：隐藏安卓版用不到的入口 */\n"
            ".app-item[href=\"/files\"],\n"
            ".app-item[href=\"/remote\"],\n"
            ".app-item[href=\"/devices\"] { display: none !important; }\n")
    rules = "".join('.app-item[href=\"/settings/%s\"] { display: none !important; }\n' % tab
                    for tab in HIDDEN_TABS)
    write(css, head + rules)

    # 设置页路由只剩 个性化
    js = os.path.join(out, "static", "settings.js")
    if os.path.isfile(js):
        src = read(js)
        src = src.replace('["personal", "network", "control", "update"]', '["personal"]')
        src = src.replace('if ($("tab-network")) await loadNetwork();', '')
        write(js, src)


def add_org_field(out: str) -> None:
    part = os.path.join(out, "partials", "settings.html")
    if not os.path.isfile(part):
        return
    html = read(part)
    if "set-org-name" in html:
        return
    anchor = '    <textarea id="set-phrase" rows="3"></textarea>'
    if anchor in html:
        write(part, html.replace(anchor, ORG_FIELD + anchor, 1))

    js = os.path.join(out, "static", "settings.js")
    if os.path.isfile(js):
        src = read(js)
        if "set-org-name" not in src:
            src = src.replace('  const PERSONAL = [\n    { id: "set-phrase", key: "phrase" },',
                              '  const PERSONAL = [\n    { id: "set-org-name", key: "org_name" },\n'
                              '    { id: "set-phrase", key: "phrase" },')
            src = src.replace('  function fill() {\n    $("set-phrase").value = cfg.phrase || "";',
                              '''  /* 组织名称：改完立刻反映到网页标题上 */
  function applyOrgName() {
    const name = String(cfg.org_name || "").trim();
    const el = document.getElementById("cc-title");
    if (el) el.textContent = name || "班级叫号器";
    document.title = name ? name + " · 班级叫号器" : "班级叫号器";
    try { localStorage.setItem("cc_org", name); } catch (e) { /* 隐私模式忽略 */ }
  }

  function fill() {
    if ($("set-org-name")) $("set-org-name").value = cfg.org_name || "";
    $("set-phrase").value = cfg.phrase || "";''')
            src = src.replace("    previewPhrase();\n  }\n\n  async function save(",
                              "    previewPhrase();\n    applyOrgName();\n  }\n\n  async function save(")
            src = src.replace("      cfg = d.config;\n      toast(",
                              "      cfg = d.config;\n      applyOrgName();\n      toast(")
            write(js, src)


def patch_router(out: str) -> None:
    """让网页标题/顶栏全局跟随组织名称（切页、刷新都生效）。"""
    r = os.path.join(out, "static", "router.js")
    if not os.path.isfile(r):
        return
    src = read(r)
    if "function applyOrg" in src:
        return
    helper = """
/* ---------------- 组织名称 ---------------- */
function applyOrg() {
  const org = String(localStorage.getItem("cc_org") || "").trim();
  if (!org) return;
  const el = document.getElementById("cc-title");
  if (el) el.textContent = org;
  const page = CC_PAGE_TITLES[ccCurrent] || "";
  document.title = page && page !== org ? org + " · " + page : org;
}

async function refreshOrg() {
  try {
    const st = await CC.api("status");
    const name = String((st && st.org_name) || "").trim();
    localStorage.setItem("cc_org", name);
    applyOrg();
  } catch (e) { /* 没登录就先不管 */ }
}
"""
    src = src.replace("let ccBusy = false;", "let ccBusy = false;\n" + helper, 1)
    src = src.replace("    markActiveNav(target);", "    applyOrg();\n    markActiveNav(target);", 1)
    src = src.replace('  navigate(CC_PAGEDEFS[start] ? start : "index", false);',
                      '  navigate(CC_PAGEDEFS[start] ? start : "index", false);\n  refreshOrg();', 1)
    write(r, src)


def fix_wording(out: str) -> None:
    """措辞统一：把「教室电脑 / 教室手机」都改成「设备」。"""
    pairs = [("教室电脑", "设备"), ("教室手机", "设备"), ("教室本机", "设备本机")]
    for dirpath, _dirs, files in os.walk(out):
        for name in files:
            if not name.endswith((".html", ".js", ".css")):
                continue
            path = os.path.join(dirpath, name)
            text = read(path)
            new = text
            for old, since in pairs:
                new = new.replace(old, since)
            if new != text:
                write(path, new)


def patch_p2p_reauth(out: str) -> None:
    """网页端：遇到 need_login 自动用存着的 PIN 补一次授权再重试。"""
    p = os.path.join(out, "static", "p2p.js")
    if not os.path.isfile(p):
        return
    src = read(p)
    if "rpcOnce" in src:
        return
    src = src.replace("  function rpc(cmd, payload) {\n    return new Promise((resolve, reject) => {",
                      "  function rpcOnce(cmd, payload) {\n    return new Promise((resolve, reject) => {", 1)
    wrapper = (
        "\n  /* 重连后主机侧授权归零 -> 自动补一次 auth.login 再重试 */\n"
        "  async function rpc(cmd, payload) {\n"
        "    try {\n      return await rpcOnce(cmd, payload);\n    } catch (e) {\n"
        "      const pin = S.pin || savedPin();\n"
        "      if (e && e.code === \"need_login\" && pin && cmd !== \"auth.login\") {\n"
        "        try {\n          await rpcOnce(\"auth.login\", { pin: pin });\n"
        "          S.authorized = true;\n          return await rpcOnce(cmd, payload);\n"
        "        } catch (e2) { throw e2; }\n      }\n      throw e;\n    }\n  }\n\n")
    idx = src.index("  function rpcOnce(cmd, payload) {")
    src = src[:idx] + wrapper + src[idx:]
    write(p, src)


def apply_all(out: str) -> None:
    add_org_field(out)
    hide_pages(out)
    patch_router(out)
    fix_wording(out)
    patch_p2p_reauth(out)
    print("post-patch:", os.path.basename(out), "（组织名称 / 删除内网服务页）")


if __name__ == "__main__":
    import sys

    target = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
        os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
        "app", "src", "main", "assets", "web")
    apply_all(target)
