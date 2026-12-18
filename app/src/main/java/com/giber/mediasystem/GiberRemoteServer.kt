package com.giber.mediasystem

import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

// TLS-only local server; each URL contains a private bearer token.
internal class RemoteServer(private val port: Int, val token: String, private val control: (String) -> String,
    tls: SSLContext, private val bindHost: String, private val frameSource: (() -> ByteArray?)? = null,
    private val metadataSource: ((String) -> String?)? = null, private val appearance: GiberAppearance.Settings, appVersion: String) {
    // GIBER_RELEASE_100B: trusted APK metadata, escaped for HTML text.
    private val appVersionHtml = appVersion.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    // GIBER_SECURITY_090: HTTPS only; explicit bind, bounded connection lifetime.
    private val secure = true
    init { require(token.matches(Regex("[0-9a-f]{32}")) && frameSource != null) }
    private val listener = (tls.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
        reuseAddress = true
        enabledProtocols = supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
        try { bind(InetSocketAddress(bindHost, port)) } catch (e: Exception) { close(); throw e }
    }
    @Volatile private var client: Socket? = null
    private val watchdog = java.util.concurrent.ScheduledThreadPoolExecutor(1) { job ->
        Thread(job, "giber-http-deadline").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private val random = SecureRandom()
    init {
        thread(name = "giber-http", isDaemon = true) {
            while (!listener.isClosed) {
                try { listener.accept().use { socket ->
                    client = socket
                    try {
                        if (!listener.isClosed) {
                            val timeout = watchdog.schedule({ runCatching { socket.close() }; Unit }, 10, TimeUnit.SECONDS)
                            try { serve(socket) } finally { timeout.cancel(false) }
                        }
                    } finally { client = null }
                } } catch (e: Exception) {
                    if (listener.isClosed) break
                    // Never log request targets, headers or exception messages that may contain credentials.
                    android.util.Log.w("GiberLab", "[HTTP] Request ended: ${e.javaClass.simpleName}")
                }
            }
        }
    }
    private fun serve(s: Socket) {
        s.soTimeout = if (secure) 3000 else 1500
        if (s is SSLSocket) s.startHandshake()
        fun reply(status: String, body: String, type: String = "text/plain") = replyBytes(s, status, body.toByteArray(Charsets.UTF_8), "$type; charset=utf-8")
        val request = try {
            GiberHttpPolicy.parse(s.getInputStream().buffered()).also { GiberHttpPolicy.authority(it, bindHost, port) }
        } catch (e: GiberHttpPolicy.Rejected) { reply(e.status, "Request rejected"); return }
        val method = request.method; val headers = request.headers
        val cmd = GiberHttpPolicy.command(request.path, token)
        if (cmd == null) { reply("404 Not Found", "Not found"); return }
        if (method == "GET" && cmd.isEmpty()) {
            val nonce = java.util.Base64.getEncoder().encodeToString(ByteArray(24).also { random.nextBytes(it) })
            val html = page().replace("<script>", "<script nonce=\"$nonce\">")
            replyBytes(s,"200 OK",html.toByteArray(Charsets.UTF_8),"text/html; charset=utf-8",nonce)
            return
        }
        if (method == "GET" && cmd == "identity.svg") {
            reply("200 OK", GIBER_IDENTITY_SVG, "image/svg+xml"); return
        }
        if (cmd.matches(Regex("media/meta/[0-9a-f-]{36}"))) {
            if (!secure || method != "GET" || headers["x-giber-control"] != "1") { reply("403 Forbidden", "Forbidden"); return }
            val data = metadataSource?.invoke(cmd.substringAfterLast('/'))
            if (data == null) reply("202 Accepted", "{}", "application/json") else reply("200 OK", data, "application/json")
            return
        }
        if (cmd == "camera/frame") {
            if (!secure || method != "GET" || headers["x-giber-control"] != "1") { reply("403 Forbidden", "Forbidden"); return }
            val jpeg = frameSource?.invoke()
            if (jpeg == null) reply("503 Service Unavailable", "No fresh frame") else replyBytes(s,"200 OK",jpeg,"image/jpeg")
            return
        }
        val read = method == "GET" && cmd == "state" && headers["x-giber-control"] == "1"
        val write = method == "POST" && headers["x-giber-control"] == "1" &&
            (headers["content-length"] == null || headers["content-length"] == "0") && "transfer-encoding" !in headers &&
            (cmd.matches(Regex("(volume|brightness)/[0-9]{1,3}")) || cmd == "rest/on" || cmd == "rest/off" ||
                cmd.matches(Regex("media/(play|favorite)/[0-9a-f-]{36}")) || cmd in setOf("media/pause","media/resume","media/stop") ||
                cmd.matches(Regex("media/(seek/[0-9]{1,6}|timer/[0-9]{1,2})")) || (secure && cmd in setOf("camera/front","camera/rear","camera/stop")))
        if (!read && !write) { reply("403 Forbidden","Forbidden"); return }
        try { reply("200 OK", control(cmd), "application/json") }
        catch (e: Exception) { reply("503 Service Unavailable", "Control unavailable") }
    }
    private fun replyBytes(s: Socket, status: String, bytes: ByteArray, type: String, nonce: String? = null) {
        val images = "img-src 'self' blob:; "
        val scripts = if (nonce == null) "'none'" else "'nonce-$nonce'"
        val h = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nContent-Security-Policy: default-src 'none'; script-src $scripts; style-src 'unsafe-inline'; connect-src 'self'; ${images}frame-ancestors 'none'; base-uri 'none'; form-action 'none'; object-src 'none'\r\n\r\n"
        s.getOutputStream().apply { write(h.toByteArray(Charsets.US_ASCII)); write(bytes); flush() }
    }
    private val GIBER_IDENTITY_SVG: String get() = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 96 96"><rect width="96" height="96" rx="20" fill="#10151c"/><path d="M 70,30 C 64,23 57,20 48,20 C 32.5,20 20,32.5 20,48 C 20,63.5 32.5,76 48,76 C 58,76 67,71 73,63 L 73,51 L 51,51" fill="none" stroke="#7dd3fc" stroke-width="7" stroke-linecap="round" stroke-linejoin="round"/><path d="M 43,37 L 58,45 L 43,53 Z" fill="#e1eaf2"/></svg>"""
    private fun page(): String {
        val html = """<!doctype html>
<html lang="es"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"><title>GIBER · Media &amp; Monitor</title><link rel="icon" type="image/svg+xml" href="/$token/identity.svg">
<style>
*{box-sizing:border-box}body{margin:0;padding:24px 18px;background:#10151c;color:#e1eaf2;font:16px system-ui;max-width:640px;margin:auto}h1{margin:4px 0;font-size:32px}p{color:#aab9ca;line-height:1.5}.grid{display:grid;grid-template-columns:1fr 1fr;gap:10px}.card{background:#202832;border:1px solid #334050;border-radius:14px;padding:16px;margin:12px 0}.grid .card{margin:0}.big{font-size:28px;font-weight:700;display:block;margin:6px 0}small{color:#aab9ca}label{display:flex;justify-content:space-between;gap:12px}input{width:100%;accent-color:#7dd3fc;margin:20px 0}button{width:100%;padding:14px;border:1px solid #4c657c;border-radius:10px;background:#244862;color:white;font:600 16px system-ui;margin-top:8px}button:disabled,input:disabled{opacity:.45}.ok{color:#86efac}.bad{color:#ffb4ab}#ips{overflow-wrap:anywhere}hr{border:0;border-top:1px solid #334050;margin:14px 0}
 .brand{display:flex;align-items:center;gap:10px;margin-bottom:6px}.brand svg{width:46px;height:46px;flex:none}.brand h1{margin:0;line-height:1.05}

body{padding-bottom:calc(150px + env(safe-area-inset-bottom, 0px))}
#transport{position:fixed;z-index:20;left:50%;bottom:0;transform:translateX(-50%);width:100%;max-width:640px;background:#18222d;border-top:1px solid #4c657c;box-shadow:0 -4px 20px #0006;padding:10px 12px calc(12px + env(safe-area-inset-bottom, 0px));}
#transport #playing{margin:0 0 6px;font-size:14px;color:#e1eaf2;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
#transport .actions{display:grid;grid-template-columns:1fr 1fr 1.15fr;gap:8px}
#transport button{margin:0;padding:12px 4px;font-size:14px;min-height:44px}
#stop{background:#873944;border-color:#bb6570}#stop:disabled{opacity:.45}
#librarySearch{box-sizing:border-box;width:100%;padding:12px;margin:12px 0 6px;border-radius:10px;background:#10151c;border:1px solid #4c657c;color:#e1eaf2;font:16px system-ui}
#library{display:grid;gap:6px;margin-top:8px}#library button{text-align:left;overflow-wrap:anywhere;margin:0;padding:10px 12px;font-size:14px;min-height:44px;background:#263847}
#library button[aria-current=true]{border-color:#7dd3fc;background:#244862}
#libraryPager{display:grid;grid-template-columns:1fr auto 1fr;align-items:center;gap:8px;margin-top:10px}#libraryPager button{margin:0;padding:10px 6px;font-size:14px}#pageLabel{font-size:12px;white-space:nowrap}
#libraryCount{display:block;margin-top:6px}#remaining{margin:8px 0 0;font-size:14px}#timer{background:#10151c;color:#e1eaf2;border:1px solid #4c657c;border-radius:8px;padding:8px;font:16px system-ui;margin:8px 0 0}
#playerCard h2{margin:0 0 10px;font-size:20px}#playerCard #seek{margin:12px 0}

body{padding-bottom:calc(205px + env(safe-area-inset-bottom, 0px))}
#transport .actions{grid-template-columns:44px 1fr 1fr 44px;gap:6px}#transport #stop{grid-column:1/-1;min-height:44px}#transport #transportProgress{height:4px;background:#415263;border-radius:4px;overflow:hidden;margin:5px 0 8px}#transportFill{height:100%;width:0;background:#7dd3fc}#transportTime{display:block;font-size:12px;margin:0 0 4px}
#filters{display:flex;gap:8px;margin-top:8px}#filters button{width:auto;margin:0;padding:8px 12px;min-height:40px;font-size:14px}#filters button[aria-pressed=true]{background:#35617c;border-color:#7dd3fc}
#library .cliprow{display:grid;grid-template-columns:minmax(0,1fr) 44px;align-items:stretch;gap:6px}#library .clipplay{display:grid;grid-template-columns:86px minmax(0,1fr);align-items:center;gap:9px;padding:8px;min-height:68px}#library .thumb{display:flex;align-items:center;justify-content:center;width:100%;aspect-ratio:16/9;border-radius:6px;overflow:hidden;background:#10151c;color:#7dd3fc;font-size:22px}#library .thumb img{width:100%;height:100%;object-fit:contain}#library .cliptitle{display:block;font-size:14px;line-height:1.3}#library .clipduration{display:block;font-size:12px;font-weight:400;color:#aab9ca;margin-top:4px}#library .favorite{padding:0;text-align:center;font-size:22px;color:#aab9ca}#library .favorite[aria-pressed=true]{color:#f7cc70}

/* GIBER_NAV_064 */
[hidden]{display:none!important}body{padding-top:16px;padding-bottom:calc(var(--dock-height,260px) + 18px);overflow-wrap:anywhere}.section-title{font-size:22px;margin:14px 0 8px}.card h2{font-size:19px;margin:0 0 10px}.brand svg{width:40px;height:40px}#status{font-size:14px;margin:6px 0 12px}.quick{grid-template-columns:repeat(2,minmax(0,1fr))}.quick button{margin:0;font-size:14px}#transport{padding:8px 12px calc(5px + env(safe-area-inset-bottom,0px));max-width:640px}#transport .actions{grid-template-columns:36px minmax(0,1fr) minmax(0,1fr) 36px;gap:6px}#transport #stop{grid-column:1/-1;min-height:44px;padding:8px 4px}#transport button{min-height:44px;padding:6px 3px}#transport #transportProgress{margin:3px 0 6px}#transport #playing{margin:0 0 3px}#cameraDock{display:flex;align-items:center;justify-content:space-between;gap:6px;margin-top:6px;color:#86efac;font-size:12px}#cameraDock button{width:auto;background:#57313a;border-color:#a25d67;padding:4px 10px;font-size:12px}#giberNav{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:4px;border-top:1px solid #334050;margin-top:7px;padding-top:3px}#giberNav button{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:3px;border:1px solid transparent;border-radius:9px;background:transparent;color:#aab9ca;font-size:11px;min-height:47px;padding:4px 1px}#giberNav button[aria-current=page]{background:#244862;border-color:#4c657c;color:#b7e8ff}#giberNav svg{width:20px;height:20px;flex:none}#giberNav span{white-space:nowrap}button:focus-visible{outline:2px solid #7dd3fc;outline-offset:2px}#panel-monitor .card{margin-top:8px}#panel-monitor img{max-width:100%}
@media(max-height:500px) and (orientation:landscape){#transport .actions{grid-template-columns:40px 1fr 1fr 40px 1.2fr}#transport #stop{grid-column:auto}#giberNav button{flex-direction:row;min-height:40px}#cameraDock button{min-height:36px}#transport #playing{font-size:12px}}
</style></head><body><div class="brand"><svg aria-hidden="true" xmlns="http://www.w3.org/2000/svg" viewBox="0 0 96 96"><rect width="96" height="96" rx="20" fill="#10151c"/><path d="M 70,30 C 64,23 57,20 48,20 C 32.5,20 20,32.5 20,48 C 20,63.5 32.5,76 48,76 C 58,76 67,71 73,63 L 73,51 L 51,51" fill="none" stroke="#7dd3fc" stroke-width="7" stroke-linecap="round" stroke-linejoin="round"/><path d="M 43,37 L 58,45 L 43,53 Z" fill="#e1eaf2"/></svg><div><h1>GIBER</h1><small id="deviceName" style="display:block;overflow-wrap:anywhere"></small><small>Media &amp; Monitor · v${appVersionHtml}</small></div></div><p id="status" class="bad">Conectando...</p>
<main id="giberPanels">
<section id="panel-home" class="giber-panel" aria-labelledby="nav-home"><h2 class="section-title">Inicio</h2>
<div class="grid"><div class="card"><small>Batería</small><span id="battery" class="big">--</span><small id="charging"></small></div><div class="card"><small>Temperatura batería</small><span id="temp" class="big">--</span><small>No es temperatura CPU</small></div></div>
<div class="card"><h2>Accesos rápidos</h2><div class="grid quick"><button type="button" data-go="library">Biblioteca</button><button type="button" data-go="monitor">Monitor</button><button type="button" data-go="control">Control</button></div></div>
<div class="card"><small>Direcciones IP</small><p id="ips">--</p><small>Tiempo del servidor</small><p id="uptime">--</p></div><p>Solo red privada. No hay transmisión de cámara ni micrófono en esta versión.</p>
</section>
<section id="panel-library" class="giber-panel" aria-labelledby="nav-library" hidden><h2 class="section-title">Biblioteca</h2>
<div id="playerCard" class="card"><h2>Reproducción</h2><label>Progreso <span id="seekval">--</span></label><input id="seek" type="range" min="0" max="0" step="1" disabled><label for="timer">Límite para el próximo video</label><select id="timer" disabled><option value="1">1 min</option><option value="3">3 min</option><option value="5" selected>5 min</option><option value="10">10 min</option><option value="15">15 min</option></select><p id="remaining"></p></div>
<div class="card"><h2>Videos locales</h2><small>Añade archivos desde la tablet. No hay reproducción automática.</small><label for="librarySearch" style="margin-top:10px">Buscar video</label><input id="librarySearch" type="search" placeholder="Nombre del video…" autocomplete="off"><div id="filters"><button id="filterAll" aria-pressed="true">Todos</button><button id="filterFav" aria-pressed="false">Favoritos</button></div><small id="libraryCount" aria-live="polite">Cargando biblioteca…</small><div id="library"></div><div id="libraryPager"><button id="prevPage" disabled>Anterior</button><span id="pageLabel">1 / 1</span><button id="nextPage" disabled>Siguiente</button></div></div>
</section>
<section id="panel-monitor" class="giber-panel" aria-labelledby="nav-monitor" hidden><h2 class="section-title">Monitor</h2><div id="giberMonitorSlot"><div class="card"><h2>Conexión segura requerida</h2><p>Abre la dirección HTTPS o escanea el QR seguro de la tablet para utilizar las cámaras.</p></div></div></section>
<section id="panel-control" class="giber-panel" aria-labelledby="nav-control" hidden><h2 class="section-title">Control</h2>
<div class="card"><label for="vol">Volumen multimedia <span id="volval">--</span></label><input id="vol" type="range" min="0" max="50" step="1" disabled><small>Límite de prueba: 50% del índice de volumen.</small><hr><label for="bright">Brillo de la app <span id="brightval">--</span></label><input id="bright" type="range" min="5" max="100" step="1" disabled><hr><label>Modo descanso <span id="rest">--</span></label><button id="restbtn" disabled>Activar descanso</button><small>Pantalla negra y brillo mínimo; toca la tablet para salir.</small></div>
</section>
</main>
<aside id="transport" aria-label="Controles de reproducción"><p id="playing" aria-live="polite">Sin reproducción</p><small id="transportTime">0:00 / 0:00</small><div id="transportProgress" role="progressbar" aria-label="Progreso"><div id="transportFill"></div></div><div class="actions"><button id="prevClip" aria-label="Video anterior" disabled>⏮</button><button id="pause" disabled>Pausar</button><button id="resume" disabled>Continuar</button><button id="nextClip" aria-label="Video siguiente" disabled>⏭</button><button id="stop" disabled>■ Detener</button></div><div id="cameraDock" hidden><span id="cameraDockStatus" role="status">Monitor</span><button type="button" id="cameraDockStop">Apagar cámara</button></div><nav id="giberNav" aria-label="Navegación principal"><button type="button" id="nav-home" data-tab="home" aria-current="page"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true"><path d="M3 10 12 3l9 7v10h-6v-6H9v6H3z" stroke-linejoin="round"/></svg><span>Inicio</span></button><button type="button" id="nav-library" data-tab="library"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true"><rect x="3" y="4" width="18" height="16" rx="2"/><path d="M8 4v16M16 4v16M3 9h5m8 0h5M3 15h5m8 0h5"/></svg><span>Videos</span></button><button type="button" id="nav-monitor" data-tab="monitor"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true"><rect x="3" y="6" width="13" height="12" rx="2"/><path d="m16 10 5-3v10l-5-3" stroke-linejoin="round"/></svg><span>Monitor</span></button><button type="button" id="nav-control" data-tab="control"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true"><path d="M4 6h16M4 12h16M4 18h16"/><circle cx="9" cy="6" r="2" fill="#18222d"/><circle cx="15" cy="12" r="2" fill="#18222d"/><circle cx="10" cy="18" r="2" fill="#18222d"/></svg><span>Control</span></button></nav></aside>
<script>
const q=id=>document.getElementById(id),base=location.pathname;let busy=false,rest=false,ready=false,mediaKey='';const editing=new Set();const pageSize=12;let clips=[],libraryPage=0,shownClips=[],activeId='',lastMediaState='idle',favoriteIds=new Set(),onlyFavorites=false;const previews=new Map();let previewBusy=false,previewCursor=0;

let currentTab='home';
function selectTab(name){if(!['home','library','monitor','control'].includes(name)||name===currentTab)return;currentTab=name;for(const section of document.querySelectorAll('.giber-panel'))section.hidden=section.id!=='panel-'+name;for(const b of q('giberNav').querySelectorAll('button')){if(b.dataset.tab===name)b.setAttribute('aria-current','page');else b.removeAttribute('aria-current')}window.scrollTo(0,0);if(name==='library')fetchPreview()}
for(const b of q('giberNav').querySelectorAll('button'))b.onclick=()=>selectTab(b.dataset.tab);
for(const b of document.querySelectorAll('[data-go]'))b.onclick=()=>selectTab(b.dataset.go);
function sizeDock(){document.body.style.setProperty('--dock-height',Math.ceil(q('transport').getBoundingClientRect().height)+'px')}
if(typeof ResizeObserver!=='undefined')new ResizeObserver(sizeDock).observe(q('transport'));window.addEventListener('resize',sizeDock);sizeDock();

function enable(on){ready=on;['vol','bright','restbtn','timer'].forEach(id=>q(id).disabled=!on);if(!on){['seek','pause','resume','stop','prevClip','nextClip'].forEach(id=>q(id).disabled=true);q('library').querySelectorAll('button').forEach(b=>b.disabled=true);q('playing').textContent='Sin conexión — control no disponible';if(!q('cameraDock').hidden){q('cameraDockStatus').textContent='Monitor: sin conexión';q('cameraDockStop').disabled=true}}}
function time(s){return Math.floor(s/60)+':'+String(s%60).padStart(2,'0')}
function searchKey(v){return String(v||'').normalize('NFD').replace(/[\u0300-\u036f]/g,'').toLocaleLowerCase()}
function cleanTitle(value){const raw=String(value||'Video');return raw.replace(/\.(mp4|m4v|mkv|mov|webm|avi|3gp|mpeg|mpg)$/i,'').replace(/\s*\[[A-Za-z0-9_-]{11}\]\s*$/,'').trim()||raw}
function adjacent(delta){const i=clips.findIndex(c=>c.id===activeId);return i<0?null:clips[i+delta]||null}
function markCurrent(){q('library').querySelectorAll('button').forEach(b=>{b.disabled=!ready;if(b.dataset.play==='1'&&['playing','paused','loading'].includes(lastMediaState)&&b.dataset.id===activeId)b.setAttribute('aria-current','true');else b.removeAttribute('aria-current')});const active=ready&&['playing','paused','loading'].includes(lastMediaState);q('prevClip').disabled=!active||!adjacent(-1);q('nextClip').disabled=!active||!adjacent(1)}
function applyPreview(row,data){const thumb=row.querySelector('.thumb'),label=row.querySelector('.clipduration');if(!thumb||!label)return;label.textContent=data.duration>0?time(data.duration):'Duración no disponible';if(data.jpeg&&typeof data.jpeg==='string'){try{const raw=atob(data.jpeg),bytes=Uint8Array.from(raw,c=>c.charCodeAt(0));const img=document.createElement('img');img.alt='';img.src=URL.createObjectURL(new Blob([bytes],{type:'image/jpeg'}));img.onload=img.onerror=()=>URL.revokeObjectURL(img.src);thumb.replaceChildren(img)}catch(e){}}}
function renderLibrary(){const terms=searchKey(q('librarySearch').value).trim().split(/\s+/).filter(Boolean);shownClips=clips.filter(item=>(!onlyFavorites||favoriteIds.has(item.id))&&terms.every(term=>searchKey(item.title).includes(term)));const pages=Math.max(1,Math.ceil(shownClips.length/pageSize));libraryPage=Math.max(0,Math.min(libraryPage,pages-1));const start=libraryPage*pageSize,end=Math.min(start+pageSize,shownClips.length);q('library').replaceChildren();q('libraryCount').textContent=(shownClips.length?String(start+1)+'–'+end:'0')+' de '+shownClips.length+' videos · '+clips.length+' en biblioteca';if(!shownClips.length)q('library').textContent=clips.length?'No hay coincidencias':'No hay videos autorizados';for(const item of shownClips.slice(start,end)){const row=document.createElement('div');row.className='cliprow';row.dataset.id=item.id;const b=document.createElement('button');b.type='button';b.className='clipplay';b.dataset.id=item.id;b.dataset.play='1';const thumb=document.createElement('span');thumb.className='thumb';thumb.textContent='▶';const info=document.createElement('span');const title=document.createElement('span');title.className='cliptitle';title.textContent=cleanTitle(item.title);const label=document.createElement('small');label.className='clipduration';label.textContent=location.protocol==='https:'?'Miniatura pendiente':'Vista previa solo en HTTPS';info.append(title,label);b.append(thumb,info);b.onclick=()=>send('media/play/'+item.id);const f=document.createElement('button');f.className='favorite';f.type='button';f.dataset.id=item.id;f.setAttribute('aria-label','Favorito: '+cleanTitle(item.title));f.setAttribute('aria-pressed',String(favoriteIds.has(item.id)));f.textContent=favoriteIds.has(item.id)?'★':'☆';f.onclick=()=>send('media/favorite/'+item.id);row.append(b,f);q('library').append(row);if(previews.has(item.id))applyPreview(row,previews.get(item.id))}q('pageLabel').textContent=(libraryPage+1)+' / '+pages;q('prevPage').disabled=libraryPage===0;q('nextPage').disabled=libraryPage>=pages-1;q('filterAll').setAttribute('aria-pressed',String(!onlyFavorites));q('filterFav').setAttribute('aria-pressed',String(onlyFavorites));markCurrent()}
async function fetchPreview(){if(currentTab!=='library'||previewBusy||busy||!ready||document.hidden||location.protocol!=='https:')return;const rows=Array.from(q('library').querySelectorAll('.cliprow'));const todo=rows.filter(row=>!previews.has(row.dataset.id));if(!todo.length)return;const row=todo[previewCursor++%todo.length],id=row.dataset.id;previewBusy=true;const c=new AbortController(),timeout=setTimeout(()=>c.abort(),3000);try{const r=await fetch(base+'/media/meta/'+id,{headers:{'X-Giber-Control':'1'},cache:'no-store',signal:c.signal});if(r.status!==200)return;const data=await r.json();if(!clips.some(item=>item.id===id))return;if(previews.size>=160)previews.delete(previews.keys().next().value);previews.set(id,data);for(const current of q('library').querySelectorAll('.cliprow'))if(current.dataset.id===id)applyPreview(current,data)}catch(e){}finally{clearTimeout(timeout);previewBusy=false}}
q('librarySearch').addEventListener('input',()=>{libraryPage=0;renderLibrary()});q('prevPage').onclick=()=>{libraryPage--;renderLibrary()};q('nextPage').onclick=()=>{libraryPage++;renderLibrary()};q('filterAll').onclick=()=>{onlyFavorites=false;libraryPage=0;renderLibrary()};q('filterFav').onclick=()=>{onlyFavorites=true;libraryPage=0;renderLibrary()};q('prevClip').onclick=()=>{const item=adjacent(-1);if(item)send('media/play/'+item.id)};q('nextClip').onclick=()=>{const item=adjacent(1);if(item)send('media/play/'+item.id)};setInterval(fetchPreview,1100);
function displayMedia(value){const en=document.documentElement.lang==='en';return ({idle:en?'Idle':'Inactivo',loading:en?'Loading':'Cargando',playing:en?'Playing':'Reproduciendo',paused:en?'Paused':'En pausa',error:en?'Error':'Error'})[value]||value}
function paintMedia(s){activeId=s.mediaId||'';lastMediaState=s.mediaStatus;const items=s.library||[],favs=s.favorites||[],key=JSON.stringify([items,favs]);if(key!==mediaKey){mediaKey=key;clips=items;favoriteIds=new Set(favs);renderLibrary()}markCurrent();q('playing').textContent=s.mediaError||(s.mediaTitle?cleanTitle(s.mediaTitle)+' — '+displayMedia(s.mediaStatus):'Sin reproducción');const duration=s.duration||0,pos=s.position||0;q('transportTime').textContent=time(pos)+' / '+time(duration);q('transportFill').style.width=(duration>0?Math.min(100,100*pos/duration):0)+'%';const active=['playing','paused','loading'].includes(s.mediaStatus);q('pause').disabled=s.mediaStatus!=='playing';q('resume').disabled=s.mediaStatus!=='paused';q('stop').disabled=!active;q('seek').disabled=!(s.duration>0&&['playing','paused'].includes(s.mediaStatus));if(!editing.has('seek')){q('seek').max=s.duration||0;q('seek').value=s.position||0;q('seekval').textContent=time(s.position||0)+' / '+time(s.duration||0)}if(!editing.has('timer'))q('timer').value=String(s.timerMinutes);q('remaining').textContent=active?'Tiempo restante de sesión: '+time(s.remaining):''}
function status(ok,msg){q('status').className=ok?'ok':'bad';q('status').textContent=msg}
function paint(s){q('deviceName').textContent=s.deviceName&&s.deviceName!=='GIBER'?s.deviceName:'';q('battery').textContent=s.battery===null?'--':s.battery+'%';q('charging').textContent=s.charging?'Con alimentación':'Sin alimentación';q('temp').textContent=s.temp===null?'--':s.temp.toFixed(1)+' °C';
if(!editing.has('vol')){q('vol').value=Math.min(50,s.volume);q('volval').textContent=s.volume+'%'}
if(!editing.has('bright')){q('bright').value=s.brightness;q('brightval').textContent=s.brightness+'%'}
rest=s.rest;q('rest').textContent=rest?'Activo':'Inactivo';q('restbtn').textContent=rest?'Restaurar pantalla':'Activar descanso';q('ips').textContent=s.ips||'--';q('uptime').textContent=s.uptime+' s';enable(true);paintMedia(s);if(typeof paintCamera==='function')paintCamera(s);status(true,'Conectado a GIBER')}
async function request(path,method='GET'){const c=new AbortController(),timer=setTimeout(()=>c.abort(),3500);try{const r=await fetch(base+'/'+path,{method,headers:{'X-Giber-Control':'1'},cache:'no-store',signal:c.signal});if(!r.ok)throw Error('HTTP '+r.status);return await r.json()}finally{clearTimeout(timer)}}
async function poll(){if(busy)return;busy=true;try{paint(await request('state'))}catch(e){enable(false);status(false,'Sin conexión. Reintentando…')}finally{busy=false}}
async function send(path){if(!ready)return; // serialize with a pending poll
if(busy){setTimeout(()=>send(path),120);return}busy=true;try{paint(await request(path,'POST'))}catch(e){enable(false);status(false,'No se confirmó el comando')}finally{busy=false}}
for(const [id,cmd] of [['vol','volume'],['bright','brightness']]){const e=q(id);e.addEventListener('pointerdown',()=>editing.add(id));e.addEventListener('input',()=>{editing.add(id);q(id+'val').textContent=e.value+'%'});e.addEventListener('change',()=>{editing.delete(id);send(cmd+'/'+e.value)});e.addEventListener('pointercancel',()=>editing.delete(id));e.addEventListener('blur',()=>editing.delete(id));e.addEventListener('pointerup',()=>editing.delete(id))}
const seek=q('seek');seek.onpointerdown=()=>editing.add('seek');seek.oninput=()=>{editing.add('seek');q('seekval').textContent=time(Number(seek.value))};seek.onchange=()=>{editing.delete('seek');send('media/seek/'+seek.value)};seek.onpointercancel=()=>editing.delete('seek');seek.onblur=()=>editing.delete('seek');q('timer').onfocus=()=>editing.add('timer');q('timer').onblur=()=>editing.delete('timer');q('timer').onchange=()=>{editing.delete('timer');send('media/timer/'+q('timer').value)};q('pause').onclick=()=>send('media/pause');q('resume').onclick=()=>send('media/resume');q('stop').onclick=()=>send('media/stop');q('restbtn').onclick=()=>send('rest/'+(rest?'off':'on'));poll();setInterval(poll,2000);
</script></body></html>"""
        if (!secure) return html.replace("No hay transmisión de cámara ni micrófono en esta versión.", "Control multimedia HTTP. Cámara solo en el panel HTTPS indicado en la tablet.")
        val rendered = html.replace("<div id=\"giberMonitorSlot\"><div class=\"card\"><h2>Conexión segura requerida</h2><p>Abre la dirección HTTPS o escanea el QR seguro de la tablet para utilizar las cámaras.</p></div></div>", monitorCard)
            .replace("No hay transmisión de cámara ni micrófono en esta versión.", "Panel HTTPS. Sin audio ni grabación. Monitor complementario.")
            .replace("</body></html>", monitorScript + "</body></html>")
        return GiberAppearance.web(rendered, appearance)
    }
    private val monitorCard: String get() = """<div class="card"><h2>Baby Monitor</h2><p id="camstatus">Conectando…</p><div style="background:#080c11;aspect-ratio:4/3;display:flex;align-items:center;justify-content:center;overflow:hidden"><img id="camimg" alt="" style="display:none;max-width:100%;max-height:100%;object-fit:contain"></div><div class="grid"><button id="camfront" disabled>Frontal</button><button id="camrear" disabled>Trasera</button></div><button id="camstop" disabled>Detener cámara</button><small id="camdetail">Habilita el monitor en la tablet.</small></div>"""
    private val monitorScript: String get() = """<script>
let cameraState='off', cameraFacing='', cameraAllowed=false, camRotation=0, camURL='', camPending=false, camGen=0, lastFrame=0, camRequest=null;
function clearCam(){camGen++;if(camRequest)camRequest.abort();q('camimg').style.display='none';q('camimg').removeAttribute('src');if(camURL)URL.revokeObjectURL(camURL);camURL='';lastFrame=0}
function paintCamera(s){const prev=cameraState,face=cameraFacing;cameraState=s.cameraState;cameraFacing=s.cameraFacing;cameraAllowed=s.cameraAllowed;camRotation=s.cameraRotation||0;if(face!==cameraFacing||!['live','starting'].includes(cameraState))clearCam();q('camfront').disabled=!s.cameraFrontAvailable||!cameraAllowed||cameraState==='starting'||(cameraState==='live'&&cameraFacing==='front');q('camrear').disabled=!s.cameraRearAvailable||!cameraAllowed||cameraState==='starting'||(cameraState==='live'&&cameraFacing==='rear');q('camstop').disabled=!['live','starting'].includes(cameraState);q('camstatus').textContent=(!s.cameraFrontAvailable&&!s.cameraRearAvailable)?'Sin cámara compatible — modo multimedia':(cameraAllowed?'':'Bloqueado en tablet — ')+cameraState+' · '+(cameraFacing==='front'?'Frontal':'Trasera');q('camdetail').textContent=s.cameraDetail||s.cameraResolution||(!s.cameraFrontAvailable&&!s.cameraRearAvailable?'El resto de GIBER sigue disponible.':'Hasta 5 imágenes/s; sin grabación.');const live=['live','starting'].includes(cameraState);q('cameraDock').hidden=!live;q('cameraDockStatus').textContent=cameraState==='starting'?'Monitor iniciando':'Monitor activo · '+(cameraFacing==='front'?'Frontal':'Trasera');q('cameraDockStop').disabled=!ready||!live}
function chooseCam(which){clearCam();cameraState='starting';q('cameraDock').hidden=false;q('cameraDockStatus').textContent='Monitor iniciando';q('cameraDockStop').disabled=!ready;send('camera/'+which)}
q('camfront').onclick=()=>chooseCam('front');q('camrear').onclick=()=>chooseCam('rear');function stopCam(){clearCam();cameraState='off';send('camera/stop')}q('camstop').onclick=stopCam;q('cameraDockStop').onclick=stopCam;
async function cameraTick(){if(document.hidden||!ready||!['live','starting'].includes(cameraState)){if(camURL)clearCam();return}if(lastFrame&&Date.now()-lastFrame>1500)clearCam();if(camPending)return;camPending=true;const gen=camGen,c=new AbortController();camRequest=c;const timeout=setTimeout(()=>c.abort(),2500);try{const r=await fetch(base+'/camera/frame',{headers:{'X-Giber-Control':'1'},cache:'no-store',signal:c.signal});if(!r.ok)return;const blob=await r.blob();if(gen!==camGen||document.hidden||!['live','starting'].includes(cameraState))return;const next=URL.createObjectURL(blob),old=camURL;camURL=next;const img=q('camimg');img.style.transform='rotate('+camRotation+'deg)';img.src=next;img.style.display='block';lastFrame=Date.now();if(old)URL.revokeObjectURL(old)}catch(e){}finally{clearTimeout(timeout);camRequest=null;camPending=false}}
function leaveCamera(){clearCam();if(['live','starting'].includes(cameraState)){cameraState='off';fetch(base+'/camera/stop',{method:'POST',headers:{'X-Giber-Control':'1'},keepalive:true}).catch(()=>{})}}
document.addEventListener('visibilitychange',()=>{if(document.hidden)leaveCamera()});window.addEventListener('pagehide',leaveCamera);setInterval(cameraTick,250);
</script>"""
    fun close() { runCatching { listener.close() }; runCatching { client?.close() }; watchdog.shutdownNow() }
}

