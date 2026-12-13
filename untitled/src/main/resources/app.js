/* Authenticated screens use the Java API; payment status is only changed by signed Pey webhooks. */
const paths = {
  home:'M3 10 12 3l9 7v10H3z M9 20v-7h6v7',
  charge:'M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M14 14h2v2h-2z M20 14v6h-6v-2',
  history:'M3 11a9 9 0 1 1 2 7 M3 4v7h7 M12 7v5l3 2',
  cut:'M3 11a9 9 0 1 1 2 7 M3 4v7h7 M12 7v5l3 2',
  accounts:'M3 10h18 M5 10v9m5-9v9m4-9v9m5-9v9M3 21h18M2 7l10-5 10 5z',
  coupon:'M3 7h18v4a2 2 0 0 0 0 4v4H3v-4a2 2 0 0 0 0-4z M9 7v12 M14 11h3m-3 4h3',
  premium:'m3 6 5 5 4-8 4 8 5-5-2 14H5z',
  chat:'M4 4h16v12H9l-5 4z M8 8h8m-8 4h5',
  arrow:'M5 12h14m-6-6 6 6-6 6',
  up:'m7 17 10-10M7 7h10v10',
  lock:'M6 10h12v11H6z M8 10V7a4 4 0 0 1 8 0v3',
  money:'M3 5h18v14H3z M7 9h.01M17 15h.01 M15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0',
  check:'m5 12 4 4L19 6',
  info:'M12 11v6 M12 7h.01 M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0',
  more:'M5 12h.01M12 12h.01M19 12h.01'
};
const icon = name => `<svg class="icon" viewBox="0 0 24 24" aria-hidden="true"><path d="${paths[name] || paths.charge}"/></svg>`;
const menus = [['home','Inicio'],['charge','Cobrar'],['history','Historial'],['cut','Corte del día'],['accounts','Perfiles de cobro'],['coupon','Cupones'],['premium','Plan Premium'],['chat','Asistente']];
const demoMenus = [['demo','Inicio demo'],['demo-history','Historial'],['demo-accounts','Cuentas'],['demo-coupons','Cupones'],['demo-premium','Premium'],['demo-chat','Asistente']];
const demoViews = new Set(demoMenus.map(([id])=>id));
const records = [];
let amount = '0', selectedRecord = null, activeCharge = null, currentUser = null;
let accessToken = sessionStorage.getItem('pagoFacilAccessToken'), chargeError = '';
let accountsData = [], campaignsData = [], selectedAccountId = '', selectedCampaignId = '';
let accountError = '', campaignError = '';
let historyStatus = '', historyQuery = '', historyFrom = '', historyTo = '', historyAccountId = '';
let historyPageSize = 20, historyOffset = 0, historyTotal = 0;
let reportDate = localDateValue(), reportAccountId = '', reportTimeZone = Intl.DateTimeFormat().resolvedOptions().timeZone || 'America/Mexico_City';
let dailyReportData = null, dailyReportError = '', dailyReportLoading = false;
let premiumData = null, premiumError = '', publicCouponData = null, publicCouponError = '';
let assistantMessages = [];
let apiPollTimer = null, isPollingCharge = false, pollingErrorShown = false;
let historyLoading = false, historyError = '', soundEnabled = true, vibrationEnabled = true;
let lastChargeRequest = null, chargeDeliveryUncertain = false;
const demoRecords = [
  {name:'Venta de mostrador',amount:420,status:'PAID',time:'Hoy · 11:24'},
  {name:'Pedido para recoger',amount:285,status:'PENDING',time:'Hoy · 10:52'},
  {name:'Servicio de ejemplo',amount:950,status:'PAID',time:'Ayer · 18:16'}
];
let demoHistoryStatus='ALL', demoHistorySearch='', demoSelectedAccount='Principal';
let demoCouponShown=false, demoPremiumRequested=false, demoChatMessages=[];
try {
  soundEnabled = localStorage.getItem('pagoFacilSoundEnabled') !== 'false';
  vibrationEnabled = localStorage.getItem('pagoFacilVibrationEnabled') !== 'false';
} catch {}
const money = n => n.toLocaleString('es-MX',{style:'currency',currency:'MXN'});
function localDateValue(){const now=new Date();return `${now.getFullYear()}-${String(now.getMonth()+1).padStart(2,'0')}-${String(now.getDate()).padStart(2,'0')}`}
function renderNavigation(){
  const isDemoAdmin=Boolean(currentUser?.isDemoAdmin);
  const visibleMenus=isDemoAdmin?demoMenus:menus;
  const menuIcon=id=>icon(id==='demo'?'home':id.replace('demo-',''));
  document.querySelector('#navigation').innerHTML=visibleMenus.map(([id,label])=>`<button class="nav-item" data-view="${id}">${menuIcon(id)}<span class="nav-label-text">${label}</span>${id==='chat'?'<span class="nav-pill">PREMIUM</span>':''}</button>`).join('');
  document.querySelector('#mobile-navigation').innerHTML=[...visibleMenus.slice(0,3).map(([id,label])=>`<button class="mobile-nav-item" data-view="${id}">${menuIcon(id)}<span>${label}</span></button>`),`<button class="mobile-nav-item" id="open-more-menu" aria-haspopup="dialog" aria-controls="more-menu">${icon('more')}<span>Más</span></button>`].join('');
  const moreLinks=document.querySelector('#more-menu .more-sheet-links');
  if(moreLinks)moreLinks.innerHTML=visibleMenus.slice(3).map(([id,label])=>`<button class="more-link" data-view="${id}">${menuIcon(id)}<span>${label}</span></button>`).join('')
    +(currentUser?'<button class="more-link" id="mobile-logout">Cerrar sesión</button>':'');
  document.body.classList.toggle('is-demo-admin',isDemoAdmin);
}
function getApiBaseUrl(){
  let nativeUrl='';
  try{nativeUrl=window.PagoFacilNative?.getApiBaseUrl?.()||''}catch{}
  const raw=nativeUrl||(location.hostname==='appassets.androidplatform.net'?'':location.origin);
  if(!raw)return '';
  try{const url=new URL(raw);return url.protocol==='https:'||['localhost','127.0.0.1'].includes(url.hostname)?url.origin:''}catch{return ''}
}
const apiBaseUrl=getApiBaseUrl();
function updateConnectionStatus(isOnline, message = isOnline ? 'En línea' : 'Sin conexión'){
  const status=document.querySelector('#connection-status');
  if(!status)return;
  status.classList.toggle('offline',!isOnline);
  const label=status.querySelector('span');
  if(label)label.textContent=message;
  status.setAttribute('aria-label',message);
}
class ConnectionError extends Error {}
function setQrConnectivityNotice(message=''){
  const notice=document.querySelector('#charge-connectivity');
  if(!notice)return;
  notice.textContent=message;
  notice.hidden=!message;
}
async function apiRequest(path,{method='GET',body,auth=true}={}){
  if(!apiBaseUrl)throw new Error('La URL HTTPS de la API no está configurada para esta app.');
  const headers={Accept:'application/json'};
  if(body!==undefined)headers['Content-Type']='application/json';
  if(auth&&accessToken)headers.Authorization=`Bearer ${accessToken}`;
  let response;
  try{response=await fetch(`${apiBaseUrl}${path}`,{method,headers,body:body===undefined?undefined:JSON.stringify(body),credentials:'omit'})}
  catch{updateConnectionStatus(false,'Servidor no disponible');throw new ConnectionError('No fue posible conectar con el servidor. Verifica tu conexión y la URL de la API.')}
  updateConnectionStatus(true,'Servidor disponible');
  if(response.status===401&&auth){
    clearSession();
    if(currentView!=='login'&&currentView!=='register'){
      render('login');
      toast('Tu sesión venció. Inicia sesión de nuevo.');
    }
  }
  if(response.status===204)return null;
  let result={};
  try{result=await response.json()}catch{}
  if(!response.ok){
    const message=result.error?.message||'La solicitud no pudo completarse.';
    if(path==='/api/charges'&&method==='POST'&&response.status>=500)throw new ConnectionError('El servidor no pudo confirmar si creó el cobro. Verifica el historial antes de intentar otro.');
    throw new Error(message);
  }
  return result;
}
function clearSession(){accessToken=null;currentUser=null;records.splice(0);accountsData=[];campaignsData=[];assistantMessages=[];premiumData=null;activeCharge=null;selectedRecord=null;demoHistoryStatus='ALL';demoHistorySearch='';demoSelectedAccount='Principal';demoCouponShown=false;demoPremiumRequested=false;demoChatMessages=[];stopChargePolling();sessionStorage.removeItem('pagoFacilAccessToken');updateProfile()}
function updateProfile(){
  renderNavigation();
  let logoutButton=document.querySelector('#logout');
  const avatarInitials = currentUser ? (currentUser.businessName||'').slice(0,2).toUpperCase()||'PF' : 'PF';
  const businessText = currentUser ? currentUser.businessName : 'PAGO FÁCIL';
  const profileName = currentUser ? currentUser.fullName : 'Iniciar sesión';
  const profileEmail = currentUser ? currentUser.email : 'Accede a tu cuenta';
  // Sidebar business
  const sidebarBusiness = document.querySelector('#sidebar-business');
  if(sidebarBusiness) sidebarBusiness.textContent = businessText;
  const sidebarAvatar = document.querySelector('#sidebar-avatar');
  if(sidebarAvatar) sidebarAvatar.textContent = avatarInitials;
  // Profile button in sidebar-bottom
  const profileNameEl = document.querySelector('#profile-name');
  if(profileNameEl) profileNameEl.textContent = profileName;
  const profileEmailEl = document.querySelector('#profile-email');
  if(profileEmailEl) profileEmailEl.textContent = profileEmail;
  // Topbar avatar
  const topbarAvatar = document.querySelector('#topbar-avatar');
  if(topbarAvatar) topbarAvatar.textContent = avatarInitials;
  const topbarAvatarHeader = document.querySelector('#topbar-avatar-header');
  if(topbarAvatarHeader) topbarAvatarHeader.textContent = avatarInitials;
  // Legacy selectors kept for compatibility with other parts of app.js
  const bizEl = document.querySelector('.business strong');
  if(bizEl) bizEl.textContent = businessText;
  const profileStrongEl = document.querySelector('.profile strong');
  if(profileStrongEl) profileStrongEl.textContent = profileName;
  const profileSmallEl = document.querySelector('.profile small');
  if(profileSmallEl) profileSmallEl.textContent = profileEmail;
  if(currentUser){
    if(!logoutButton){logoutButton=document.createElement('button');logoutButton.id='logout';logoutButton.className='subtle';logoutButton.textContent='Cerrar sesión';document.querySelector('.sidebar-bottom').append(logoutButton)}
  }else{
    logoutButton?.remove();
  }
  updateConnectionStatus(currentUser?.isDemoAdmin||navigator.onLine,
    currentUser?.isDemoAdmin?'Datos ficticios':navigator.onLine?'En línea':'Sin conexión');
}
function formatDate(value){return new Date(value).toLocaleString('es-MX',{dateStyle:'medium',timeStyle:'short'})}
function escapeHtml(value){return String(value??'').replace(/[&<>"']/g,char=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]))}
function mapCharge(charge){
  const statusLabel=charge.status==='PAID'?'Recibido':charge.status==='EXPIRED'?'Vencido':charge.status==='CANCELLED'?'Cancelado':'Pendiente';
  return {...charge,id:charge.id,name:charge.concept,time:formatDate(charge.createdAt),amount:charge.amount===null?null:Number(charge.amount),statusLabel,type:charge.status==='PAID'?'paid':charge.status==='EXPIRED'?'expired':charge.status==='CANCELLED'?'error':'pending'};
}
async function loadCharges({limit=historyPageSize,offset=historyOffset,filters={}}={}){
  historyLoading=true;
  historyError='';
  const status=document.querySelector('#history-load-status');
  if(status)status.textContent='Cargando historial…';
  const retry=document.querySelector('#refresh-history');
  if(retry){retry.disabled=true;retry.textContent='Cargando…'}
  if(currentView==='history'&&!records.length){const tableView=document.querySelector('#history-table');if(tableView)tableView.innerHTML=''}
  try{
    const params=new URLSearchParams({limit:String(limit),offset:String(offset),...filters});
    const result=await apiRequest(`/api/charges?${params}`);
    records.splice(0,records.length,...result.items.map(mapCharge));
    historyTotal=result.total;
    historyOffset=offset;
    historyLoading=false;
    if(currentView==='home')document.querySelector('#content').innerHTML=home();
    if(currentView==='history')document.querySelector('#content').innerHTML=history();
  }catch(error){
    historyLoading=false;
    if(!accessToken){render('login');return}
    historyError=error.message;
    if(currentView==='history')document.querySelector('#content').innerHTML=history();
    toast(error.message);
  }finally{
    const refresh=document.querySelector('#refresh-history');
    if(refresh){refresh.disabled=false;refresh.textContent=historyError?'Reintentar':'Actualizar'}
  }
}
function setSession(session){accessToken=session.accessToken;currentUser=session.user;sessionStorage.setItem('pagoFacilAccessToken',accessToken);updateProfile()}
function formatQrImage(image){
  if(typeof image!=='string'||!image)return '';
  if(/^data:image\/(png|jpeg|webp);base64,[A-Za-z0-9+/=]+$/i.test(image))return image;
  if(/^[A-Za-z0-9+/]+={0,2}$/.test(image))return `data:image/png;base64,${image}`;
  return '';
}
function stopChargePolling(){if(apiPollTimer){clearInterval(apiPollTimer);apiPollTimer=null}}
async function refreshActiveCharge(){
  if(!activeCharge||isPollingCharge)return;
  isPollingCharge=true;
  try{
    const result=await apiRequest(`/api/charges/${encodeURIComponent(activeCharge.id)}`);
    const wasPaid=activeCharge.status==='PAID';
    activeCharge=result.charge;
    updateConnectionStatus(true,'Servidor disponible');
    setQrConnectivityNotice('');
    pollingErrorShown=false;
    const existingIndex=records.findIndex(record=>record.id===activeCharge.id);
    if(existingIndex>=0)records[existingIndex]=mapCharge(activeCharge);
    else records.unshift(mapCharge(activeCharge));
    if(activeCharge.status==='PAID'){
      stopChargePolling();
      if(!wasPaid){playPaymentFeedback();toast('Pago recibido y confirmado por el servidor.')}
      render('paid');
    }
    else if(activeCharge.status==='EXPIRED'){stopChargePolling();render('expired');toast('El QR venció. Verifica el historial antes de generar otro.')}
    else{
      const status=document.querySelector('#charge-status');
      if(status)status.textContent=chargeCountdown(activeCharge.expiresAt);
    }
  }catch(error){
    if(!accessToken){stopChargePolling();render('login')}
    else{
      updateConnectionStatus(false,'Servidor no disponible');
      setQrConnectivityNotice('No podemos confirmar el estado del pago. Mantén esta pantalla abierta; seguiremos consultando.');
      if(!pollingErrorShown){pollingErrorShown=true;toast(error.message)}
    }
  }
  finally{isPollingCharge=false}
}
function chargeCountdown(expiresAt){
  if(!expiresAt)return 'Esperando pago · Sin vencimiento';
  const remaining=Math.max(0,Math.floor((new Date(expiresAt).getTime()-Date.now())/1000));
  if(remaining===0)return 'QR vencido · verificando el pago';
  return `Esperando pago · ${String(Math.floor(remaining/60)).padStart(2,'0')}:${String(remaining%60).padStart(2,'0')}`;
}
function startChargePolling(){stopChargePolling();refreshActiveCharge();apiPollTimer=setInterval(refreshActiveCharge,2000)}
let pagoAudioContext=null;
// Safari/iOS deja el AudioContext suspendido si no hubo un gesto del usuario:
// se crea y desbloquea con el primer toque (teclas del teclado de cobro) y se
// reutiliza en cada aviso, en lugar de crear uno frío al llegar el pago (#79).
document.addEventListener('pointerdown',()=>{try{const T=window.AudioContext||window.webkitAudioContext;if(T){if(!pagoAudioContext)pagoAudioContext=new T();if(pagoAudioContext.state==='suspended')pagoAudioContext.resume().catch(()=>{})}}catch{}},{passive:true});
function playPaymentFeedback(){
  if(soundEnabled){
    try{
      const AudioContextType=window.AudioContext||window.webkitAudioContext;
      if(AudioContextType){
        if(!pagoAudioContext)pagoAudioContext=new AudioContextType();
        const context=pagoAudioContext;
        if(context.state==='suspended')context.resume().catch(()=>{});
        const oscillator=context.createOscillator();
        const volume=context.createGain();
        oscillator.type='sine';
        oscillator.frequency.setValueAtTime(660,context.currentTime);
        oscillator.frequency.setValueAtTime(880,context.currentTime+0.12);
        volume.gain.setValueAtTime(0.0001,context.currentTime);
        volume.gain.exponentialRampToValueAtTime(0.12,context.currentTime+0.03);
        volume.gain.exponentialRampToValueAtTime(0.0001,context.currentTime+0.36);
        oscillator.connect(volume);
        volume.connect(context.destination);
        oscillator.onended=()=>{};
        oscillator.start();
        oscillator.stop(context.currentTime+0.38);
      }
    }catch{}
  }
  if(vibrationEnabled){
    try{
      navigator.vibrate?.([100,60,130]);
    }catch{}
  }
}
const button = (text,view,style='primary') => `<button class="${style}" data-view="${view}">${text}</button>`;
const head = (tag,title,description,action='') => `<section class="page-head"><div><span class="eyebrow cyan">${tag}</span><h1>${title}</h1><p>${description}</p></div>${action}</section>`;
const stats = () => {const report=dailyReportData;const total=report?Number(report.totalReceived):null;const count=report?Number(report.paymentCount):null;return `<section class="stats"><article class="stat"><div class="stat-top">Total recibido ${icon('money')}</div><div class="metric-value">${total===null?'—':money(total)}</div><span class="stat-note">Pagos confirmados del ${escapeHtml(report?.date||'día seleccionado')}</span></article><article class="stat"><div class="stat-top">Pagos recibidos ${icon('charge')}</div><div class="metric-value">${count===null?'—':count}</div><span class="stat-note">Corte por zona horaria local</span></article><article class="stat"><div class="stat-top">Promedio por pago ${icon('up')}</div><div class="metric-value">${!count?'—':money(total/count)}</div><span class="stat-note">Solo pagos confirmados</span></article></section>`};
function displayChargeAmount(record){return record.amount===null&&!Number(record.totalReceived)?'Monto libre':money(Number(record.totalReceived||record.amount||0))}
function table(rows=records){return `<div class="table-wrap"><table><thead><tr><th>CONCEPTO / FECHA</th><th>MONTO RECIBIDO / SOLICITADO</th><th>ESTADO</th><th>MÉTODO</th><th></th></tr></thead><tbody>${rows.map(r=>`<tr><td><div class="transaction"><span class="transaction-icon">${icon('charge')}</span><span><strong>${escapeHtml(r.name)}</strong><small>${escapeHtml(r.time)}</small></span></div></td><td><strong>${displayChargeAmount(r)}</strong></td><td><span class="status ${r.type}">${r.statusLabel}</span></td><td>QR · CoDi</td><td><button class="row-action" data-record="${escapeHtml(r.id)}" aria-label="Ver detalle del cobro">↗</button></td></tr>`).join('')}</tbody></table>${rows.length?'':'<div class="empty">Aún no hay cobros en tu cuenta.</div>'}</div>`}
const activity = () => `<section class="card activity"><div class="card-header"><div><h2>Últimos movimientos</h2><p>Así se está moviendo tu negocio hoy.</p></div><button class="text-button" data-view="history">Ver todo el historial ↗</button></div>${table()}</section>`;
function home(){const today=new Date().toLocaleDateString('es-MX',{weekday:'long',day:'numeric',month:'long'}).toUpperCase();return head(today,'Tu negocio, en movimiento.',`Hola, ${escapeHtml(currentUser?.fullName||'bienvenido')}. Aquí están tus cobros confirmados.`,button(`${icon('charge')} Nuevo cobro`,'charge'))+stats()+`<section class="dashboard-grid"><article class="card"><div class="card-header"><div><h2>Corte de hoy</h2><p>${dailyReportLoading?'Actualizando el resumen…':dailyReportError?escapeHtml(dailyReportError):`Zona horaria: ${escapeHtml(dailyReportData?.timeZone||reportTimeZone)}`}</p></div><button class="secondary" data-view="cut">Ver corte</button></div><div class="chart-total"><strong>${dailyReportData?money(Number(dailyReportData.totalReceived)):'—'}</strong><span>${dailyReportData?`${dailyReportData.paymentCount} pagos · ${dailyReportData.chargeCount} cobros`:'Resumen pendiente de conexión'}</span></div></article><article class="card quick-charge"><div class="square-icon">${icon('charge')}</div><h2>Cobrar se siente fácil.</h2><p>Ingresa el monto, comparte tu QR y consulta la confirmación del servidor.</p>${button(`Crear un cobro ${icon('arrow')}`,'charge','primary full')}<div class="safe">${icon('lock')} El QR se genera a través de Pey.</div></article></section>`+activity()+`<div class="notice">${icon('info')}<span>El corte suma únicamente pagos confirmados por Pey. Los perfiles de cobro de la app organizan tus ventas; no cambian la cuenta bancaria de liquidación configurada en Pey.</span><button class="text-button" data-view="accounts">Administrar perfiles ↗</button></div>`}
function charge(){
  if(!accessToken)return head('CUENTA REQUERIDA','Inicia sesión para cobrar.','Los cobros se guardan en tu cuenta y se crean en el servidor.')+`<section class="card charge-card"><p>Registra una cuenta o inicia sesión para generar un QR de pago válido.</p>${button('Iniciar sesión','login')}${button('Crear cuenta','register','secondary')}</section>`;
  const selectedExpiration=Number(lastChargeRequest?.expiration||600);
  const conceptValue=escapeHtml(lastChargeRequest?.concept||'');
  const accountId=lastChargeRequest?.accountId||selectedAccountId;
  const campaignId=lastChargeRequest?.campaignId||selectedCampaignId;
  return head('COBRA A TU MANERA','Un monto. Un QR. Listo.','El QR se crea con Pey y el servidor confirma el pago.')+`<section class="card charge-card"><div class="amount-label">¿Cuánto vas a cobrar?</div><input class="amount-input" id="amount" aria-label="Monto en pesos" inputmode="decimal" value="${amount==='0'?'$0.00':money(Number(amount))}" readonly><div class="keypad">${['1','2','3','4','5','6','7','8','9','.','0','⌫'].map(k=>`<button data-key="${k}" aria-label="${k==='⌫'?'Borrar último dígito':k==='.'?'Separador decimal':k}">${k}</button>`).join('')}</div><label>Concepto (opcional)<input id="concept" placeholder="Ej. Venta de mostrador" maxlength="40" value="${conceptValue}"></label><div class="charge-options"><label>Perfil de cobro<select id="charge-account" ${accountsData.length?'':'disabled'}>${accountsData.map(account=>`<option value="${escapeHtml(account.id)}" ${account.id===accountId?'selected':''}>${escapeHtml(account.name)}${account.isDefault?' · predeterminado':''}</option>`).join('')}</select></label><label>Duración<select id="expiration"><option value="600" ${selectedExpiration===600?'selected':''}>10 minutos</option><option value="900" ${selectedExpiration===900?'selected':''}>15 minutos</option><option value="1800" ${selectedExpiration===1800?'selected':''}>30 minutos</option></select></label></div><label>Campaña de cupón (opcional)<select id="charge-campaign"><option value="">Sin cupón</option>${campaignsData.filter(campaign=>campaign.active).map(campaign=>`<option value="${escapeHtml(campaign.id)}" ${campaign.id===campaignId?'selected':''}>${escapeHtml(campaign.title)} · ${escapeHtml(campaign.discountPercent)}%</option>`).join('')}</select></label>${accountsData.length?'':'<p class="network-status" role="status">No hay perfiles disponibles. Reintenta o crea uno en Perfiles de cobro.</p>'}<button class="primary full" id="create-charge" ${accountsData.length?'':'disabled'}>${icon('charge')} Generar QR de cobro</button><p class="demo-note">El cupón se emite únicamente cuando el pago se confirma mediante webhook firmado de Pey.</p></section>`
}
const states = ['generating','qr','paid','expired','error'];
function paymentState(view){
  const configs={
    generating:['Preparando tu cobro','Solicitando un QR de pago al servidor.',icon('charge')],
    qr:['QR listo para cobrar','Pide a tu cliente que lo escanee con la app de su banco.',icon('charge')],
    paid:['¡Pago recibido!','El servidor confirmó el pago mediante Pey.',icon('check')],
    expired:['Este QR venció','Si el cliente pagó cerca del vencimiento, verifica el estado antes de crear otro cobro.','↻'],
    error:['No pudimos crear el cobro',chargeError||'El servidor no pudo preparar el QR. Revisa el historial antes de reintentar.','!']
  };
  const [title,desc,symbol]=configs[view];
  const charge=activeCharge;
  const qrImage=formatQrImage(charge?.qrImage);
  const amountValue=Number(charge?.totalReceived||charge?.amount||amount||0);
  const couponUrl=charge?.couponIssue&&apiBaseUrl?`${apiBaseUrl}${charge.couponIssue.publicPath}`:'';
  const couponNotice=view==='paid'&&charge?.couponIssue?`<section class="card"><h2>Cupón emitido por tu campaña</h2><p>${escapeHtml(charge.couponIssue.title)} · ${escapeHtml(charge.couponIssue.discountPercent)}% · ${escapeHtml(charge.couponIssue.status)}</p><button class="secondary" id="share-coupon-link" data-share-url="${escapeHtml(couponUrl)}" ${couponUrl?'':'disabled'}>Compartir cupón con tu cliente</button></section>`:'';
  const payment=charge?.payments?.length?charge.payments[charge.payments.length-1]:null;
  const receipt=view==='paid'&&charge?`<section class="receipt" aria-label="Comprobante del pago confirmado"><h3>Comprobante de pago</h3><dl><div><dt>Estado</dt><dd><span class="status paid">Confirmado</span></dd></div><div><dt>Referencia</dt><dd>${escapeHtml(charge.reference||'—')}</dd></div><div><dt>Fecha de pago</dt><dd>${payment?.paidAt?escapeHtml(formatDate(payment.paidAt)):'Confirmado por el servidor'}</dd></div><div><dt>Método</dt><dd>QR · CoDi</dd></div></dl></section>`:'';
  const requestDetails=view==='error'&&lastChargeRequest?`<div class="amount">${money(lastChargeRequest.amount)}</div><small>${escapeHtml(lastChargeRequest.concept||'Cobro')}</small>`:'';
  const errorDescription=view==='error'&&chargeDeliveryUncertain?'No sabemos si el servidor alcanzó a crear el cobro. Revisa el historial antes de intentar otro para evitar duplicados.':escapeHtml(desc);
  const qrDetails=view==='qr'?`${qrImage?`<div class="qr"><img src="${qrImage}" alt="QR de pago CoDi generado por Pey"></div>`:'<p>El proveedor no devolvió la imagen QR. Verifica la conexión o vuelve a intentar antes de compartir el cobro.</p>'}<span class="status pending" id="charge-status">${chargeCountdown(charge?.expiresAt)}</span><p id="charge-connectivity" class="network-status" role="status" aria-live="polite" hidden></p><p class="demo-note">El estado se actualiza automáticamente.</p>`:'';
  const expiredNote=view==='expired'?'<p class="demo-note">El vencimiento no confirma ni revierte un pago; verifica el historial si tienes dudas.</p><p id="charge-connectivity" class="network-status" role="status" aria-live="polite" hidden></p>':'';
  const errorActions=chargeDeliveryUncertain?`${button('Revisar historial','history')}${button('Volver al cobro','charge','secondary')}`:`<button class="primary" id="retry-charge">Reintentar este cobro</button>${button('Volver al cobro','charge','secondary')}`;
  const actions=view==='generating'?'':view==='qr'?`${button('Actualizar estado','refresh-charge','secondary')}${button('Crear otro cobro','charge','danger')}`:view==='expired'?`${button('Verificar pago','refresh-charge','secondary')}${button('Crear otro cobro','charge')}`:view==='paid'?`${button('Crear nuevo cobro','charge')}${button('Ver historial','history','secondary')}<button class="secondary" id="toggle-payment-sound" aria-pressed="${soundEnabled}">${soundEnabled?'Desactivar sonido':'Activar sonido'}</button><button class="secondary" id="toggle-payment-vibration" aria-pressed="${vibrationEnabled}">${vibrationEnabled?'Desactivar vibración':'Activar vibración'}</button>`:errorActions;
  return head('PAGO SEGURO','Tu cobro, bajo control.','Estado confirmado por la API de PAGO FÁCIL.')+`<section class="card state-card"><div class="state-symbol ${view==='paid'?'success':view==='error'?'error':''}">${symbol}</div><h2>${title}</h2><p>${errorDescription}</p>${charge?`<div class="amount">${money(amountValue)}</div><small>${escapeHtml(charge.concept||'Cobro')} · Referencia ${escapeHtml(charge.reference||'—')}</small>${receipt}`:requestDetails}${couponNotice}${qrDetails}${expiredNote}<div class="state-actions">${view==='generating'?'<span class="spinner" role="status" aria-label="Preparando el cobro"></span>':actions}</div></section>`
}
function history(){
  if(!accessToken)return head('CUENTA REQUERIDA','Inicia sesión para ver tus cobros.','Tu historial es privado y está asociado a tu cuenta.')+button('Iniciar sesión','login');
  const loadMessage=historyLoading?'Cargando historial…':historyError?`No se pudo actualizar: ${escapeHtml(historyError)}${records.length?' Se mantienen en solo lectura; pueden estar desactualizados.':''}`:'';
  const first=historyTotal?historyOffset+1:0;
  const last=Math.min(historyOffset+historyPageSize,historyTotal);
  const historyContent=historyError&&!records.length?'':table();
  return head('CADA COBRO CUENTA','Tu historial, en orden.','Busca y filtra datos guardados en el servidor.',button('Corte del día','cut','secondary'))+`<section class="card"><div class="card-header"><h2>Todos tus cobros</h2><button class="secondary" id="refresh-history" ${historyLoading?'disabled':''}>${historyLoading?'Cargando…':historyError?'Reintentar':'Actualizar'}</button></div><div id="history-load-status" role="status" aria-live="polite">${loadMessage}</div><form id="history-filter-form" class="form-grid filters"><label>Buscar<input name="search" id="history-search" maxlength="80" value="${escapeHtml(historyQuery)}" placeholder="Concepto, folio o referencia"></label><label>Estado<select name="status" id="history-status"><option value="">Todos los estados</option><option value="PAID" ${historyStatus==='PAID'?'selected':''}>Recibidos</option><option value="PENDING" ${historyStatus==='PENDING'?'selected':''}>Pendientes</option><option value="EXPIRED" ${historyStatus==='EXPIRED'?'selected':''}>Vencidos</option><option value="CANCELLED" ${historyStatus==='CANCELLED'?'selected':''}>Cancelados</option></select></label><label>Desde<input name="from" type="date" value="${escapeHtml(historyFrom)}"></label><label>Hasta<input name="to" type="date" value="${escapeHtml(historyTo)}"></label><label>Perfil<select name="accountId"><option value="">Todos los perfiles</option>${accountsData.map(account=>`<option value="${escapeHtml(account.id)}" ${historyAccountId===account.id?'selected':''}>${escapeHtml(account.name)}</option>`).join('')}</select></label><button class="primary" type="submit">Aplicar filtros</button></form><p class="stat-note">${loadMessage||`Mostrando ${first}–${last} de ${historyTotal} cobros.`}</p><div id="history-table">${historyContent}</div><div class="pager"><button class="secondary" id="history-prev" ${historyOffset===0||historyLoading?'disabled':''}>Anterior</button><span>Página ${Math.floor(historyOffset/historyPageSize)+1} · ${historyTotal} resultados</span><button class="secondary" id="history-next" ${historyOffset+historyPageSize>=historyTotal||historyLoading?'disabled':''}>Siguiente</button></div></section>`
}
function detail(){const r=selectedRecord;if(!r)return history();const issue=r.couponIssue;const shareUrl=issue&&apiBaseUrl?`${apiBaseUrl}${issue.publicPath}`:'';return head('DETALLE DE COBRO','Detalle del cobro','Información devuelta por la API.',button('Volver al historial','history','secondary'))+`<section class="card charge-card"><span class="status ${r.type}">${r.statusLabel}</span><div class="amount" style="font-size:44px;margin:25px 0">${money(Number(r.totalReceived||r.amount||0))}</div>${[['Concepto',escapeHtml(r.name)],['Perfil de cobro',escapeHtml(r.accountName||'—')],['Fecha',escapeHtml(r.time)],['Método','QR · CoDi'],['Referencia',escapeHtml(r.reference||'—')],['Número de pagos',r.paymentCount||0],['Monto solicitado',r.amount===null?'A definir por el cliente':money(Number(r.amount))]].map(([k,v])=>`<div class="detail-row"><span>${k}</span><strong>${v}</strong></div>`).join('')}${issue?`<section class="card"><h2>Cupón emitido por pago confirmado</h2><p>${escapeHtml(issue.title)} · ${escapeHtml(issue.discountPercent)}% · ${escapeHtml(issue.status)}</p><button class="secondary" id="share-coupon-link" data-share-url="${escapeHtml(shareUrl)}" ${shareUrl?'':'disabled'}>Compartir enlace del cupón</button></section>`:''}</section>`}
function accounts(){return head('CONFIGURACIÓN DEL NEGOCIO','Perfiles de cobro','Organiza los cobros por sucursal o caja. No son cuentas bancarias ni cambian la liquidación de Pey.')+`<section class="card"><h2>Agregar perfil</h2><form id="account-form" class="form-grid"><label>Nombre del perfil<input name="name" required maxlength="80" placeholder="Ej. Sucursal Centro"></label><button class="primary">Crear perfil</button></form></section><div class="account-list">${accountsData.map(account=>`<section class="card account"><div class="square-icon">${icon('accounts')}</div><div class="account-info"><h3>${escapeHtml(account.name)}</h3><p>${account.isDefault?'Se usa de forma predeterminada en nuevos cobros.':'Perfil disponible para seleccionar al cobrar.'}</p>${account.isDefault?'<span class="status">Predeterminado</span>':''}</div>${account.isDefault?'<button class="secondary" disabled>Predeterminado</button>':`<button class="secondary" data-set-account="${escapeHtml(account.id)}">Usar por defecto</button><button class="danger" data-delete-account="${escapeHtml(account.id)}">Eliminar</button>`}</section>`).join('')||'<section class="card empty">Aún no tienes perfiles de cobro.</section>'}<div class="notice">${icon('info')} Estos perfiles solo etiquetan los cobros dentro de PAGO FÁCIL. La cuenta de recepción se configura por separado en Pey.</div></div>`}
function dailyClose(){const report=dailyReportData;return head('REPORTE POR DÍA LOCAL','Corte del día','Suma pagos confirmados por Pey dentro de la fecha y zona horaria elegidas.',button('Ver historial','history','secondary'))+`<section class="card"><form id="daily-filter-form" class="form-grid filters"><label>Fecha<input type="date" name="date" value="${escapeHtml(reportDate)}" required></label><label>Zona horaria<input name="timeZone" value="${escapeHtml(reportTimeZone)}" maxlength="64" placeholder="America/Mexico_City" required></label><label>Perfil<select name="accountId"><option value="">Todos los perfiles</option>${accountsData.map(account=>`<option value="${escapeHtml(account.id)}" ${reportAccountId===account.id?'selected':''}>${escapeHtml(account.name)}</option>`).join('')}</select></label><button class="primary" type="submit" ${dailyReportLoading?'disabled':''}>${dailyReportLoading?'Calculando…':'Consultar corte'}</button></form><div id="daily-report" role="status" aria-live="polite">${dailyReportError?`<p class="network-status">${escapeHtml(dailyReportError)}</p>`:report?`<div class="stats"><article class="stat"><div class="stat-top">Total recibido</div><div class="metric-value">${money(Number(report.totalReceived))}</div><span class="stat-note">Pagos confirmados</span></article><article class="stat"><div class="stat-top">Pagos</div><div class="metric-value">${report.paymentCount}</div><span class="stat-note">Incluye pagos parciales confirmados</span></article><article class="stat"><div class="stat-top">Cobros</div><div class="metric-value">${report.chargeCount}</div><span class="stat-note">Transacciones con pago</span></article></div><p class="demo-note">Fecha ${escapeHtml(report.date)} · ${escapeHtml(report.timeZone)}. Esta vista no incluye pagos no confirmados ni representa una liquidación bancaria.</p>`:'<p class="demo-note">Consulta un día para obtener el corte desde el servidor.</p>'}</div></section>`}
function auth(register=false){return head('BIENVENIDO A PAGO FÁCIL',register?'Empieza algo más fácil.':'Qué bueno tenerte aquí.','Tus credenciales se envían cifradas a tu servidor HTTPS.')+`<section class="card auth-card"><div class="square-icon">${icon(register?'accounts':'lock')}</div><h2>${register?'Crea tu negocio':'Inicia sesión'}</h2><p>${register?'Registra tu cuenta para comenzar a cobrar.':'Accede para consultar y crear cobros.'}</p><form id="auth-form" class="form-grid" data-register="${register}">${register?'<label>Nombre del negocio<input name="businessName" required maxlength="120" placeholder="Ej. La tiendita de Ana" autocomplete="organization"></label><label>Tu nombre<input name="fullName" required maxlength="120" placeholder="Nombre y apellido" autocomplete="name"></label>':''}<label>Correo electrónico<input name="email" type="email" required maxlength="254" placeholder="hola@tunegocio.com" autocomplete="email"></label><label>Contraseña<input name="password" type="password" minlength="8" maxlength="128" required placeholder="Al menos 8 caracteres" autocomplete="${register?'new-password':'current-password'}"></label><button class="primary">${register?'Crear cuenta':'Iniciar sesión'} ${icon('arrow')}</button></form><div class="auth-foot"><small>${register?'¿Ya tienes cuenta?':'¿Es tu primera vez?'}</small>${button(register?'Inicia sesión':'Crea tu cuenta',register?'login':'register','text-button')}</div><p class="demo-note">Necesitas una API HTTPS configurada para continuar.</p></section>`}
function premium(){const active=premiumData?.plan==='PREMIUM'&&premiumData?.status==='ACTIVE';return head('ESTADO DE TU PLAN','Plan Premium','Consulta el estado registrado de tu cuenta y solicita información sin activar pagos.')+`<section class="card premium-card"><span class="eyebrow cyan">PAGO FÁCIL PREMIUM</span><h2>${active?'Tu plan está activo.':'Conoce Premium cuando esté disponible.'}</h2><p>${active?'Tu cuenta tiene acceso al asistente premium.':'Aún no hay precio final ni proveedor de suscripción conectado. No se realizará ningún cobro desde esta pantalla.'}</p><div class="status">Plan ${escapeHtml(premiumData?.plan||'—')} · ${escapeHtml(premiumData?.status||'Estado pendiente')}</div>${premiumError?`<p class="network-status">${escapeHtml(premiumError)}</p>`:''}<ul class="features"><li>Asistente informativo con acceso restringido por plan</li><li>Estado de plan asociado a tu usuario</li><li>Sin cargo hasta configurar un proceso de contratación</li></ul>${premiumData?.interestRequested?'<p role="status">Ya registramos tu solicitud de información. No es una suscripción.</p>':`<button class="primary" id="premium-cta" ${premiumData?'':'disabled'}>Solicitar información de Premium ${icon('arrow')}</button>`}<p class="demo-note">El precio, los términos, la facturación y la activación requieren aprobación comercial y un proveedor de pagos.</p></section>`}
function coupons(){return head('PROMOCIONES','Cupones por pagar con QR','Crea las reglas de una campaña; un cupón individual se emite solo después de confirmar un cobro.')+`<section class="card"><h2>Nueva campaña</h2><form id="coupon-campaign-form" class="form-grid"><label>Nombre<input name="title" required maxlength="80" placeholder="Ej. Gracias por volver"></label><label>Descripción<input name="description" required maxlength="200" placeholder="10% de descuento en tu próxima compra"></label><label>Descuento (%)<input name="discountPercent" type="number" min="0.01" max="100" step="0.01" required></label><label>Vigencia (días)<input name="validDays" type="number" min="1" max="365" step="1" value="30" required></label><label class="full-width">Términos para el cliente<textarea name="terms" required maxlength="500" rows="3" placeholder="Indica restricciones, fechas, productos excluidos y condiciones de uso."></textarea></label><button class="primary">Crear campaña</button></form><p class="demo-note">Define términos completos y revisa requisitos legales/de consumo aplicables antes de publicar la promoción.</p></section><section class="card"><h2>Tus campañas</h2>${campaignsData.map(campaign=>`<article class="campaign-row"><div><strong>${escapeHtml(campaign.title)} · ${escapeHtml(campaign.discountPercent)}%</strong><p>${escapeHtml(campaign.description)} · ${campaign.validDays} días</p><small>${campaign.active?'Activa para nuevos cobros':'Inactiva; no genera nuevos cupones'}</small></div>${campaign.active?`<button class="secondary" data-deactivate-campaign="${escapeHtml(campaign.id)}">Desactivar</button>`:'<span class="status">Inactiva</span>'}</article>`).join('')||'<p class="empty">Todavía no hay campañas.</p>'}</section><section class="card"><h2>Canjear un cupón</h2><p>El canje se registra en tu cuenta y solo el negocio propietario puede confirmarlo.</p><form id="coupon-redeem-form" class="form-grid"><label>Código del cupón<input name="token" required minlength="20" maxlength="64" autocomplete="off"></label><button class="secondary">Validar y canjear</button></form></section>`}
function publicCoupon(){if(publicCouponError)return head('CUPÓN','No pudimos mostrar este cupón.','El enlace puede ser incorrecto o el cupón no existir.')+`<section class="card"><p class="network-status">${escapeHtml(publicCouponError)}</p></section>`;if(!publicCouponData)return head('CUPÓN','Cargando promoción.','Consultando las condiciones vigentes.')+`<section class="card"><span class="spinner" role="status" aria-label="Cargando cupón"></span></section>`;const coupon=publicCouponData;const statusLabel=coupon.status==='AVAILABLE'?'Vigente':coupon.status==='REDEEMED'?'Canjeado':'Vencido';return head('PROMOCIÓN DEL NEGOCIO','Un beneficio para tu próxima compra.','Consulta el negocio emisor y las condiciones del cupón.')+`<section class="coupon"><span class="eyebrow cyan">${escapeHtml(coupon.businessName)}</span><div class="discount">${escapeHtml(coupon.discountPercent)}%</div><h2>${escapeHtml(coupon.title)}</h2><p>${escapeHtml(coupon.description)}</p><span class="status ${coupon.status==='AVAILABLE'?'paid':'expired'}">${statusLabel}</span><div class="coupon-code" aria-label="Código individual del cupón">${escapeHtml(coupon.token)}</div><p>Válido hasta ${escapeHtml(formatDate(coupon.expiresAt))}. Presenta este código en el negocio emisor.</p><p class="coupon-terms">${escapeHtml(coupon.terms)}</p><p class="demo-note">Cupón individual de un solo canje. No se solicitan datos personales en esta página; la aceptación final corresponde al negocio emisor.</p></section>`}
function chat(){const active=premiumData?.plan==='PREMIUM'&&premiumData?.status==='ACTIVE';const conversation=assistantMessages.map(message=>`<div class="message ${message.role}"><strong>${message.role==='user'?'Tú':'Asistente'}</strong><p>${escapeHtml(message.text)}</p></div>`).join('');return head('ASISTENTE PREMIUM','Ayuda para tu operación','Respuestas informativas sobre el uso de PAGO FÁCIL. No es asesoría ni un modelo externo.')+`<section class="card chat-card">${premiumError?`<p class="network-status">${escapeHtml(premiumError)}</p>`:''}${active?`<div class="chat-messages" id="messages" aria-live="polite">${conversation||'<div class="message">Pregunta sobre cobros QR, historial, corte diario o cupones.</div>'}</div><form class="chat-form" id="chat-form"><label class="sr-only" for="chat-input">Tu pregunta</label><input id="chat-input" name="message" placeholder="Escribe una pregunta…" aria-label="Tu pregunta" maxlength="500" required><button class="primary" aria-label="Enviar pregunta">${icon('arrow')}</button></form><p class="demo-note">Respuestas predefinidas, sin proveedor de IA. El texto de los mensajes no se almacena; se registra solo el uso para limitarlo a 20 por hora.</p>`:`<h2>${premiumData?'Se requiere Premium activo':'Consultando tu plan…'}</h2><p>El asistente solo está disponible con una suscripción Premium activa. No se enviará tu pregunta mientras no tengas acceso.</p>${button('Ver Plan Premium','premium','secondary')}`}</section>`}
const demoBack=()=>button('Volver a demos','demo','secondary');
function demoHome(){return `<section class="demo-hero"><span class="demo-badge">VISTA DEMO · SOLO DATOS FICTICIOS</span><p class="eyebrow">PAGO FÁCIL</p><h1>Explora las funciones.</h1><p>Estas pantallas son una muestra local: no consultan ni modifican cobros, cuentas o datos de clientes.</p></section><section class="demo-panel"><div class="demo-card-grid"><button class="demo-tile" data-view="demo-history">${icon('history')}<span><strong>Historial y corte</strong><small>Revisa movimientos de ejemplo.</small></span>${icon('arrow')}</button><button class="demo-tile" data-view="demo-accounts">${icon('accounts')}<span><strong>Varias cuentas</strong><small>Cambia entre perfiles ficticios.</small></span>${icon('arrow')}</button><button class="demo-tile" data-view="demo-coupons">${icon('coupon')}<span><strong>Cupones</strong><small>Previsualiza una promoción.</small></span>${icon('arrow')}</button><button class="demo-tile" data-view="demo-premium">${icon('premium')}<span><strong>Plan Premium</strong><small>Conoce una solicitud simulada.</small></span>${icon('arrow')}</button><button class="demo-tile" data-view="demo-chat">${icon('chat')}<span><strong>Asistente</strong><small>Prueba respuestas locales.</small></span>${icon('arrow')}</button></div><p class="demo-warning">Nada de lo que hagas aquí se guarda ni inicia un pago real.</p></section>`}
function demoHistory(){const normalized=demoHistorySearch.trim().toLocaleLowerCase('es-MX');const rows=demoRecords.filter(record=>(demoHistoryStatus==='ALL'||record.status===demoHistoryStatus)&&(!normalized||record.name.toLocaleLowerCase('es-MX').includes(normalized)));return `<section class="demo-hero"><span class="demo-badge">VISTA DEMO</span><p class="eyebrow">MOVIMIENTOS FICTICIOS</p><h1>Historial y corte</h1><p>Ejemplos locales, sin conexión con el historial real.</p></section><section class="demo-panel"><div class="demo-filter-row" role="group" aria-label="Filtrar movimientos"><button class="demo-filter" data-demo-filter="ALL" aria-pressed="${demoHistoryStatus==='ALL'}">Todos</button><button class="demo-filter" data-demo-filter="PAID" aria-pressed="${demoHistoryStatus==='PAID'}">Pagados</button><button class="demo-filter" data-demo-filter="PENDING" aria-pressed="${demoHistoryStatus==='PENDING'}">Pendientes</button></div><form id="demo-history-form" class="demo-search"><label for="demo-history-search">Buscar movimiento</label><input id="demo-history-search" name="search" value="${escapeHtml(demoHistorySearch)}" maxlength="80" placeholder="Concepto de ejemplo"><button class="primary">Buscar</button></form><div class="demo-record-list" aria-live="polite">${rows.map(record=>`<article class="demo-record"><span class="demo-record-icon">${icon('money')}</span><span class="demo-record-info"><strong>${escapeHtml(record.name)}</strong><small>${escapeHtml(record.time)}</small></span><strong class="demo-record-amount">${money(record.amount)}</strong><span class="status ${record.status==='PAID'?'paid':'pending'}">${record.status==='PAID'?'Pagado':'Pendiente'}</span></article>`).join('')||'<p class="demo-empty" role="status">No hay movimientos ficticios que coincidan.</p>'}</div><p class="demo-warning">Datos ficticios; no son pagos reales ni una liquidación.</p>${demoBack()}</section>`}
function demoAccounts(){const accounts=['Principal','Sucursal Centro'];return `<section class="demo-hero"><span class="demo-badge">VISTA DEMO</span><p class="eyebrow">ORGANIZACIÓN FICTICIA</p><h1>Varias cuentas</h1><p>Selecciona un perfil de ejemplo para ver cómo se organizaría la operación.</p></section><section class="demo-panel"><div class="demo-account-list">${accounts.map((name,index)=>`<button class="demo-account ${demoSelectedAccount===name?'selected':''}" data-demo-account="${name}" aria-pressed="${demoSelectedAccount===name}"><span class="demo-account-icon">${icon('accounts')}</span><span><strong>${name}</strong><small>${index===0?'Cuenta principal ficticia':'Sucursal de ejemplo'}</small></span><span class="demo-check" aria-hidden="true">${demoSelectedAccount===name?'✓':''}</span></button>`).join('')}</div><p class="demo-local-state" role="status">Perfil seleccionado: <strong>${escapeHtml(demoSelectedAccount)}</strong>. Los cobros reales no cambian.</p><p class="demo-warning">Esta selección solo existe en esta pantalla y no se guarda.</p>${demoBack()}</section>`}
function demoCoupons(){return `<section class="demo-hero"><span class="demo-badge">VISTA DEMO</span><p class="eyebrow">PROMOCIÓN FICTICIA</p><h1>Cupones</h1><p>Previsualiza una oferta sin publicarla ni asociarla con una campaña real.</p></section><section class="demo-panel"><article class="demo-coupon-card"><span class="demo-coupon-label">EJEMPLO · CAFÉ LUNA</span><strong>15<small>%</small></strong><h2>Un detalle para tu próxima visita</h2><p>Descuento ficticio en una compra de ejemplo.</p><button class="primary" id="demo-coupon-show">${demoCouponShown?'Ocultar enlace de ejemplo':'Ver enlace de ejemplo'}</button>${demoCouponShown?'<p class="demo-local-state" role="status">https://pago-facil.demo/cupon/demo · No está publicado</p>':''}</article><p class="demo-warning">No se genera un código válido y no se publica ninguna promoción.</p>${demoBack()}</section>`}
function demoPremium(){return `<section class="demo-hero"><span class="demo-badge">VISTA DEMO</span><p class="eyebrow">EXPERIENCIA FICTICIA</p><h1>Plan Premium</h1><p>Una muestra de cómo se presentaría información de un plan.</p></section><section class="demo-panel"><article class="demo-premium-card"><span class="demo-premium-mark">${icon('premium')}</span><h2>Más herramientas para tu negocio</h2><ul><li>Asistente informativo</li><li>Funciones organizadas en un solo lugar</li><li>Sin suscripción real en esta demostración</li></ul><button class="primary" id="demo-premium-cta">Solicitar información de ejemplo</button>${demoPremiumRequested?'<p class="demo-local-state" role="status">Solo es una confirmación visual: no se inició compra, cobro ni suscripción.</p>':''}</article><p class="demo-warning">No hay facturación ni contratación conectada.</p>${demoBack()}</section>`}
function demoChat(){const conversation=demoChatMessages.map(message=>`<div class="demo-chat-message ${message.role}"><strong>${message.role==='user'?'Tú':'Asistente demo'}</strong><p>${escapeHtml(message.text)}</p></div>`).join('');return `<section class="demo-hero"><span class="demo-badge">VISTA DEMO</span><p class="eyebrow">RESPUESTAS LOCALES</p><h1>Asistente</h1><p>Prueba una conversación sin IA y sin enviar texto al servidor.</p></section><section class="demo-panel"><div class="demo-chat-log" role="log" aria-label="Conversación de demostración" aria-live="polite">${conversation||'<p class="demo-text-muted">Pregúntame cómo consultar un cobro de ejemplo.</p>'}</div><form id="demo-chat-form" class="demo-chat-form"><label for="demo-chat-text">Tu pregunta</label><div><input id="demo-chat-text" name="message" maxlength="500" placeholder="Escribe una pregunta…" required><button class="primary">Enviar</button></div><p id="demo-chat-validation" class="demo-validation" role="status" hidden>Escribe una pregunta para continuar.</p></form><p class="demo-warning">El texto solo se muestra en esta pantalla; no se envía a una IA ni se guarda.</p>${demoBack()}</section>`}
const views={home,charge,history,cut:dailyClose,detail,accounts,login:()=>auth(),register:()=>auth(true),premium,coupon:coupons,'public-coupon':publicCoupon,chat,demo:demoHome,'demo-history':demoHistory,'demo-accounts':demoAccounts,'demo-coupons':demoCoupons,'demo-premium':demoPremium,'demo-chat':demoChat};
let currentView='login';
function renderCurrentView(){const content=document.querySelector('#content');if(!content||!views[currentView])return;content.innerHTML=views[currentView]();if(accountError&&['accounts','charge','history','cut'].includes(currentView))content.insertAdjacentHTML('afterbegin',`<p class="network-status" role="status">No se pudieron cargar los perfiles: ${escapeHtml(accountError)} <button class="secondary" id="refresh-accounts">Reintentar</button></p>`);if(campaignError&&['coupon','charge'].includes(currentView))content.insertAdjacentHTML('afterbegin',`<p class="network-status" role="status">No se pudieron cargar las campañas: ${escapeHtml(campaignError)} <button class="secondary" id="refresh-campaigns">Reintentar</button></p>`)}
async function loadAccounts(){
  try{
    const result=await apiRequest('/api/accounts');
    accountsData=result.items||[];
    accountError='';
    if(!accountsData.some(account=>account.id===selectedAccountId))selectedAccountId=accountsData.find(account=>account.isDefault)?.id||'';
  }catch(error){accountError=error.message}
  if(['accounts','charge','history','cut'].includes(currentView))renderCurrentView();
}
async function loadCampaigns(){
  try{const result=await apiRequest('/api/coupons/campaigns');campaignsData=result.items||[];campaignError=''}
  catch(error){campaignError=error.message}
  if(['coupon','charge'].includes(currentView))renderCurrentView();
}
async function loadDailyReport(date=reportDate,accountId=reportAccountId){
  if(!accessToken)return;
  dailyReportLoading=true;dailyReportError='';
  const params=new URLSearchParams({date,timeZone:reportTimeZone});if(accountId)params.set('accountId',accountId);
  try{const result=await apiRequest(`/api/reports/daily?${params}`);dailyReportData=result;dailyReportError=''}
  catch(error){dailyReportError=error.message}
  finally{dailyReportLoading=false;if(currentView==='cut'||currentView==='home')renderCurrentView()}
}
async function loadPremium(){
  if(!accessToken)return;
  premiumError='';
  try{premiumData=await apiRequest('/api/premium')}
  catch(error){premiumError=error.message}
  if(currentView==='premium'||currentView==='chat')renderCurrentView();
}
async function loadPublicCoupon(){
  publicCouponData=null;publicCouponError='';
  const query=location.hash.slice(1).split('?').slice(1).join('?');
  const token=new URLSearchParams(query).get('token');
  if(!token){publicCouponError='El enlace no contiene un código de cupón.';renderCurrentView();return}
  try{const result=await apiRequest(`/api/public/coupons/${encodeURIComponent(token)}`,{auth:false});publicCouponData={...result.coupon,token}}
  catch(error){publicCouponError=error.message}
  if(currentView==='public-coupon')renderCurrentView();
}
function render(view){
  if(view.includes('?'))view=view.split('?')[0];
  if(!views[view]&&!states.includes(view))view='home';
  if(demoViews.has(view)&&!accessToken)view='login';
  else if(demoViews.has(view)&&!currentUser?.isDemoAdmin)view='home';
  else if(currentUser?.isDemoAdmin&&!demoViews.has(view)&&!['login','register','public-coupon'].includes(view))view='demo';
  if(['qr','paid','expired'].includes(view)){
    const status=activeCharge?.status;
    if(!activeCharge)view='charge';
    else if(view==='paid'&&status!=='PAID')view=status==='EXPIRED'?'expired':status==='PENDING'?'qr':'charge';
    else if(view==='expired'&&status!=='EXPIRED')view=status==='PAID'?'paid':status==='PENDING'?'qr':'charge';
    else if(view==='qr'&&status!=='PENDING')view=status==='PAID'?'paid':status==='EXPIRED'?'expired':'charge';
  }
  if(!accessToken&&['home','charge','history','cut','detail','accounts','coupon','premium','chat'].includes(view))view='login';
  if(view!=='qr')stopChargePolling();
  currentView=view;
  document.querySelector('#content').innerHTML=views[view]?views[view]():paymentState(view);
  document.body.classList.toggle('is-auth-view',['login','register','public-coupon'].includes(view));
  document.querySelector('#breadcrumb').textContent=[...menus,...demoMenus].find(([id])=>id===view)?.[1]||({login:'Iniciar sesión',register:'Registro',detail:'Detalle de cobro','public-coupon':'Cupón público'}[view])||'Estado del cobro';
  document.querySelectorAll('.nav-item').forEach(b=>b.classList.toggle('active',b.dataset.view===view||(states.includes(view)&&b.dataset.view==='charge')));
  const mobileView=states.includes(view)?'charge':view==='detail'?'history':view;
  document.querySelectorAll('.mobile-nav-item[data-view]').forEach(b=>b.classList.toggle('active',b.dataset.view===mobileView));
  const moreMenu=document.querySelector('#more-menu');
  if(moreMenu.open)moreMenu.close();
  if(view!=='public-coupon'&&location.hash!==`#${view}`)historyApi(view);
  if(view==='qr')startChargePolling();
  if(accessToken&&view==='home'){reportDate=localDateValue();reportAccountId='';dailyReportData=null;loadCharges({limit:10,offset:0,filters:{}});loadDailyReport(reportDate,'')}
  if(accessToken&&view==='history')loadCharges({limit:historyPageSize,offset:historyOffset,filters:historyFilters()});
  if(accessToken&&['charge','accounts','history','cut'].includes(view))loadAccounts();
  if(accessToken&&['charge','coupon'].includes(view))loadCampaigns();
  if(accessToken&&view==='cut')loadDailyReport();
  if(accessToken&&['premium','chat'].includes(view))loadPremium();
  if(view==='public-coupon')loadPublicCoupon();
  window.scrollTo(0,0);
}
function historyFilters(){const filters={};if(historyStatus)filters.status=historyStatus;if(historyQuery)filters.search=historyQuery;if(historyFrom)filters.from=historyFrom;if(historyTo)filters.to=historyTo;if(historyAccountId)filters.accountId=historyAccountId;if(historyFrom||historyTo)filters.timeZone=reportTimeZone;return filters}
function historyApi(view){window.history.replaceState(null,'',`#${view}`)}
let toastTimer;
function toast(message){const el=document.querySelector('#toast');el.textContent=message;el.style.display='block';clearTimeout(toastTimer);toastTimer=setTimeout(()=>el.style.display='none',4000)}
async function createChargeFromForm(target, savedRequest=null){
  const numericAmount=savedRequest?.amount??Number(amount);
  if(!Number.isFinite(numericAmount)||numericAmount<=0||numericAmount>999999.99)return toast('Ingresa un monto entre $0.01 y $999,999.99 MXN.');
  const request=savedRequest||{
    concept:document.querySelector('#concept')?.value.trim()||'Cobro',
    amount:numericAmount,
    expiration:Number(document.querySelector('#expiration')?.value||600),
    accountId:document.querySelector('#charge-account')?.value||selectedAccountId,
    campaignId:document.querySelector('#charge-campaign')?.value||null
  };
  lastChargeRequest=request;
  chargeDeliveryUncertain=false;
  target.disabled=true;
  chargeError='';
  activeCharge=null;
  render('generating');
  try{
    const result=await apiRequest('/api/charges',{method:'POST',body:request});
    activeCharge=result.charge;
    records.unshift(mapCharge(activeCharge));
    render('qr');
  }catch(error){chargeError=error.message;chargeDeliveryUncertain=error instanceof ConnectionError;if(!accessToken){render('login')}else render('error')}
  finally{target.disabled=false}
}
async function submitAuthForm(form){
  const values=Object.fromEntries(new FormData(form).entries());
  const register=form.dataset.register==='true';
  const payload=register?{businessName:values.businessName,fullName:values.fullName,email:values.email,password:values.password}:{email:values.email,password:values.password};
  const submitButton=form.querySelector('button');
  submitButton.disabled=true;
  try{
    const result=await apiRequest(register?'/api/auth/register':'/api/auth/login',{method:'POST',body:payload,auth:false});
    setSession(result);
    form.reset();
    render(!register&&currentUser?.isDemoAdmin?'demo':'home');
    toast(register?'Cuenta creada. Ya puedes generar cobros.':currentUser?.isDemoAdmin?'Sesión de administrador demo iniciada.':'Sesión iniciada.');
  }catch(error){toast(error.message)}
  finally{submitButton.disabled=false}
}
async function submitAccountForm(form){
  const submitButton=form.querySelector('button');submitButton.disabled=true;
  try{const result=await apiRequest('/api/accounts',{method:'POST',body:{name:new FormData(form).get('name')}});selectedAccountId=result.account.id;form.reset();await loadAccounts();toast('Perfil de cobro creado.')}
  catch(error){toast(error.message)}finally{submitButton.disabled=false}
}
async function submitCouponCampaignForm(form){
  const values=Object.fromEntries(new FormData(form).entries());const submitButton=form.querySelector('button');submitButton.disabled=true;
  try{await apiRequest('/api/coupons/campaigns',{method:'POST',body:{title:values.title,description:values.description,discountPercent:Number(values.discountPercent),validDays:Number(values.validDays),terms:values.terms}});form.reset();await loadCampaigns();toast('Campaña creada. Selecciónala al generar un cobro.')}
  catch(error){toast(error.message)}finally{submitButton.disabled=false}
}
async function submitRedeemForm(form){
  const token=String(new FormData(form).get('token')||'').trim();const submitButton=form.querySelector('button');submitButton.disabled=true;
  try{await apiRequest(`/api/coupons/issues/${encodeURIComponent(token)}/redeem`,{method:'POST',body:{}});form.reset();toast('Cupón canjeado y registrado.')}
  catch(error){toast(error.message)}finally{submitButton.disabled=false}
}
async function submitDailyFilterForm(form){
  const values=Object.fromEntries(new FormData(form).entries());reportDate=values.date;reportTimeZone=values.timeZone;reportAccountId=values.accountId;await loadDailyReport(reportDate,reportAccountId)
}
async function submitHistoryFilterForm(form){
  const values=Object.fromEntries(new FormData(form).entries());historyQuery=values.search.trim();historyStatus=values.status;historyFrom=values.from;historyTo=values.to;historyAccountId=values.accountId;historyOffset=0;await loadCharges({limit:historyPageSize,offset:0,filters:historyFilters()})
}
async function requestPremiumInfo(target){
  target.disabled=true;
  try{premiumData=await apiRequest('/api/premium/interest',{method:'POST',body:{}});premiumError='';renderCurrentView();toast('Solicitud de información registrada; esto no activa un plan ni un cobro.')}
  catch(error){toast(error.message)}finally{target.disabled=false}
}
async function sendAssistantMessage(form){
  const message=String(new FormData(form).get('message')||'').trim();if(!message)return;
  assistantMessages.push({role:'user',text:message});renderCurrentView();
  try{const result=await apiRequest('/api/assistant/messages',{method:'POST',body:{message}});assistantMessages.push({role:'assistant',text:result.reply})}
  catch(error){assistantMessages.push({role:'assistant',text:error.message})}
  renderCurrentView();
}
function sendDemoMessage(form){
  const message=String(new FormData(form).get('message')||'').trim();
  const validation=document.querySelector('#demo-chat-validation');
  if(!message){if(validation)validation.hidden=false;return}
  demoChatMessages.push({role:'user',text:message});
  const normalized=message.toLocaleLowerCase('es-MX');
  const reply=normalized.includes('historial')||normalized.includes('cobro')
    ?'En la demostración, el historial contiene movimientos inventados y no consulta pagos reales.'
    :'Esta es una respuesta local de muestra. No se conectó una IA ni se envió tu texto.';
  demoChatMessages.push({role:'assistant',text:reply});
  form.reset();
  render('demo-chat');
  document.querySelector('#demo-chat-text')?.focus();
}
async function logout(){
  try{if(accessToken)await apiRequest('/api/auth/logout',{method:'POST'})}catch{}
  clearSession();records.splice(0);accountsData=[];campaignsData=[];assistantMessages=[];premiumData=null;activeCharge=null;selectedRecord=null;stopChargePolling();render('login');toast('Sesión cerrada.');
}
document.addEventListener('click',e=>{
  const target=e.target.closest('button');if(!target)return;
  if(target.id==='open-more-menu'){
    document.querySelector('#more-menu')?.showModal();
    return;
  }
  if(target.id==='close-more-menu'){
    document.querySelector('#more-menu')?.close();
    return;
  }
  if(target.dataset.demoFilter){demoHistoryStatus=target.dataset.demoFilter;render('demo-history');return}
  if(target.dataset.demoAccount){demoSelectedAccount=target.dataset.demoAccount;render('demo-accounts');return}
  if(target.id==='demo-coupon-show'){demoCouponShown=!demoCouponShown;render('demo-coupons');return}
  if(target.id==='demo-premium-cta'){demoPremiumRequested=true;render('demo-premium');return}
  if(target.id==='mobile-logout'){logout();return}
  if(target.id==='logout'){logout();return}
  if(target.id==='toggle-payment-sound'){
    soundEnabled=!soundEnabled;
    try{localStorage.setItem('pagoFacilSoundEnabled',String(soundEnabled))}catch{}
    render('paid');
    return;
  }
  if(target.id==='toggle-payment-vibration'){
    vibrationEnabled=!vibrationEnabled;
    try{localStorage.setItem('pagoFacilVibrationEnabled',String(vibrationEnabled))}catch{}
    render('paid');
    return;
  }
  if(target.id==='retry-charge'){createChargeFromForm(target,lastChargeRequest);return}
  if(target.id==='refresh-history'){loadCharges({limit:historyPageSize,offset:historyOffset,filters:historyFilters()});return}
  if(target.id==='refresh-accounts'){loadAccounts();return}
  if(target.id==='refresh-campaigns'){loadCampaigns();return}
  if(target.id==='history-prev'){historyOffset=Math.max(0,historyOffset-historyPageSize);loadCharges({limit:historyPageSize,offset:historyOffset,filters:historyFilters()});return}
  if(target.id==='history-next'){historyOffset+=historyPageSize;loadCharges({limit:historyPageSize,offset:historyOffset,filters:historyFilters()});return}
  if(target.id==='refresh-charge'||target.dataset.view==='refresh-charge'){refreshActiveCharge();return}
  if(target.id==='share-coupon-link'){
    const link=target.dataset.shareUrl;
    try{
      if(window.PagoFacilNative?.shareCouponLink){window.PagoFacilNative.shareCouponLink(link);toast('Elige una aplicación para compartir el enlace.')}
      else if(navigator.share)navigator.share({title:'Cupón de PAGO FÁCIL',url:link}).catch(()=>{});
      else if(navigator.clipboard)navigator.clipboard.writeText(link).then(()=>toast('Enlace del cupón copiado.')).catch(()=>toast('No pudimos copiar el enlace.'));
      else toast(link);
    }catch{toast('No pudimos compartir el enlace.')}
    return;
  }
  if(target.dataset.view){render(target.dataset.view);return}
  if(target.dataset.key){const input=document.querySelector('#amount');if(!input)return;const k=target.dataset.key;if(k==='⌫')amount=amount.slice(0,-1)||'0';else if(k==='.'&&!amount.includes('.'))amount+='.';else if(k!=='.'&&amount.includes('.')){if(amount.split('.')[1].length<2)amount+=k}else if(k!=='.'&&amount.split('.')[0].replace(/^0+/,'').length<6)amount=amount==='0'?k:amount+k;input.value=amount==='0'?'$0.00':`$${amount}`}
  if(target.id==='create-charge')createChargeFromForm(target);
  if(target.dataset.record){selectedRecord=records.find(r=>r.id===target.dataset.record);render('detail')}
  if(target.dataset.setAccount){apiRequest(`/api/accounts/${encodeURIComponent(target.dataset.setAccount)}/default`,{method:'PUT'}).then(loadAccounts).then(()=>toast('Perfil predeterminado actualizado.')).catch(error=>toast(error.message))}
  if(target.dataset.deleteAccount&&window.confirm('¿Eliminar este perfil de cobro?')){apiRequest(`/api/accounts/${encodeURIComponent(target.dataset.deleteAccount)}`,{method:'DELETE'}).then(loadAccounts).then(()=>toast('Perfil eliminado.')).catch(error=>toast(error.message))}
  if(target.dataset.deactivateCampaign){apiRequest(`/api/coupons/campaigns/${encodeURIComponent(target.dataset.deactivateCampaign)}/deactivate`,{method:'PUT'}).then(loadCampaigns).then(()=>toast('Campaña desactivada.')).catch(error=>toast(error.message))}
  if(target.id==='premium-cta')requestPremiumInfo(target);
});
document.addEventListener('change',e=>{if(e.target.id==='charge-account')selectedAccountId=e.target.value;if(e.target.id==='charge-campaign')selectedCampaignId=e.target.value});
document.addEventListener('submit',e=>{
  const form=e.target;if(!form.id)return;
  if(form.id==='auth-form'){e.preventDefault();submitAuthForm(form)}
  if(form.id==='account-form'){e.preventDefault();submitAccountForm(form)}
  if(form.id==='coupon-campaign-form'){e.preventDefault();submitCouponCampaignForm(form)}
  if(form.id==='coupon-redeem-form'){e.preventDefault();submitRedeemForm(form)}
  if(form.id==='daily-filter-form'){e.preventDefault();submitDailyFilterForm(form)}
  if(form.id==='history-filter-form'){e.preventDefault();submitHistoryFilterForm(form)}
  if(form.id==='chat-form'){e.preventDefault();sendAssistantMessage(form)}
  if(form.id==='demo-history-form'){e.preventDefault();demoHistorySearch=String(new FormData(form).get('search')||'').trim();render('demo-history')}
  if(form.id==='demo-chat-form'){e.preventDefault();sendDemoMessage(form)}
});
window.addEventListener('hashchange',()=>render(location.hash.slice(1).split('?')[0]));
window.addEventListener('offline',()=>{
  updateConnectionStatus(false,'Sin conexión');
  if(currentView==='qr'||currentView==='expired')setQrConnectivityNotice('Sin conexión. No podemos confirmar el pago; revisa el historial al recuperar la red.');
});
window.addEventListener('online',()=>{
  updateConnectionStatus(true,'Conexión restaurada');
  if(currentView==='qr'||currentView==='expired'){
    setQrConnectivityNotice('Conexión restaurada; verificando el pago…');
    refreshActiveCharge();
  }
});
async function restoreSession(){
  if(!accessToken){render('login');return}
  try{const result=await apiRequest('/api/auth/me');currentUser=result.user;updateProfile();render(location.hash.slice(1)||(currentUser.isDemoAdmin?'demo':'home'))}
  catch(error){render('login');toast(error.message)}
}
updateProfile();
updateConnectionStatus(navigator.onLine);
if('serviceWorker' in navigator&&window.isSecureContext&&location.hostname!=='appassets.androidplatform.net')navigator.serviceWorker.register('./sw.js').catch(()=>{});
restoreSession();
