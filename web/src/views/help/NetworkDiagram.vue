<template>
  <figure>
    <svg viewBox="0 0 760 340" role="img" aria-labelledby="network-title network-desc">
      <title id="network-title">云迁移助手网络架构</title>
      <desc id="network-desc">
        浏览器访问平台。采集节点主动连接平台和云厂商 API，通过 SSH 或 WinRM 访问目标主机。
        目标主机从平台下载 Agent，安装后由 Agent 主动连接采集节点。
      </desc>
      <defs>
        <marker id="network-arrow" markerWidth="7" markerHeight="7" refX="6" refY="3.5" orient="auto">
          <path d="M0 0 7 3.5 0 7Z" fill="var(--theme-color)" />
        </marker>
      </defs>

      <g class="auxiliary">
        <rect x="18" y="30" width="126" height="44" />
        <text x="81" y="57">用户浏览器</text>
        <path class="link" d="M144 52H266" />
        <text class="port" x="205" y="42">HTTPS 443</text>
        <rect x="18" y="148" width="126" height="44" />
        <text x="81" y="175">云厂商 API</text>
        <path class="link" d="M268 170H146" />
        <text class="port" x="205" y="160">HTTPS 443</text>
      </g>

      <g class="platform">
        <rect x="268" y="22" width="224" height="60" />
        <path class="icon" d="M314 61h-17a7 7 0 0 1-1-14 10 10 0 0 1 19-1 7.6 7.6 0 0 1-1 15Z" />
        <text x="400" y="58">云迁移助手平台</text>
      </g>
      <g class="collector">
        <rect x="268" y="140" width="224" height="60" />
        <path class="icon" d="M299 158h24v10h-24zM299 172h24v10h-24zM304 163h2M304 177h2" />
        <text x="400" y="176">采集节点</text>
      </g>
      <g class="host">
        <rect x="268" y="258" width="224" height="60" />
        <path class="icon" d="M299 277h25v17h-25zM311 294v6m-7 0h14" />
        <text x="400" y="285">目标主机</text>
        <text class="port" x="400" y="304">Linux / Windows</text>
      </g>

      <path class="link" d="M380 140V84" />
      <text class="port" x="311" y="108">HTTPS 443</text>
      <text x="311" y="126">注册与下载</text>
      <text class="port" x="449" y="108">gRPC 9090</text>
      <text x="449" y="126">任务与上报</text>

      <path class="link" d="M342 200V256" />
      <text class="port" text-anchor="end" x="329" y="224">SSH 22</text>
      <text class="port" text-anchor="end" x="329" y="243">WinRM 5985 / 5986</text>
      <path class="link" d="M418 258V202" />
      <text class="port" text-anchor="start" x="431" y="224">Agent 8443</text>
      <text text-anchor="start" x="431" y="243">接入与上报</text>

      <g class="auxiliary">
        <path class="link download" d="M492 288H674Q686 288 686 276V64Q686 52 674 52H494" />
        <text x="618" y="165">安装下载</text>
        <text class="port" x="618" y="185">HTTPS 443</text>
      </g>
      <path class="link download compact" d="M492 288H564V52H494" />
    </svg>
    <figcaption>箭头指向接收连接的一方。虚线表示目标主机安装 Agent 时通过 HTTPS 443 从平台下载程序。</figcaption>
  </figure>
</template>

<style scoped lang="scss">
  figure {
    container-type: inline-size;
    margin-block: 18px;
    overflow: hidden;
    border: 1px solid var(--art-card-border);
    border-radius: var(--radius-page);
  }

  svg {
    display: block;
    width: 100%;
    max-width: none;
    font-size: 14px;
    text-anchor: middle;
    fill: var(--art-gray-800);
  }

  rect {
    rx: var(--radius-page);
    fill: var(--art-gray-100);
    stroke: var(--art-gray-300);
  }

  .platform, .collector, .host {
    font-size: 17px;
    font-weight: 600;

    rect {
      fill: var(--default-box-color);
      stroke: var(--art-gray-400);
    }
  }

  .platform rect, .collector rect {
    fill: var(--el-color-primary-light-9);
    stroke: var(--el-color-primary-light-5);
  }

  .link, .icon {
    fill: none;
    stroke: var(--theme-color);
    stroke-width: 1.8;
    stroke-linejoin: round;
  }

  .link { marker-end: url(#network-arrow); }
  .download { stroke-dasharray: 6 4; }
  .compact { display: none; }

  .port {
    font-size: 14px;
    font-weight: 500;
    fill: var(--theme-color);
  }

  figcaption {
    padding: 8px 14px;
    font-size: 13px;
    background: var(--art-gray-100);
  }

  @container (width < 640px) {
    // 窄屏聚焦平台、节点和目标主机，外围访问规则保留在下表。
    svg {
      position: relative;
      left: 50%;
      width: min(190%, 860px);
      transform: translateX(-50%);
    }

    .auxiliary { display: none; }
    .compact { display: block; }
  }
</style>
