"use strict";(self.webpackChunkfittrack_frontend=self.webpackChunkfittrack_frontend||[]).push([[759],{759(e,t,n){n.r(t),n.d(t,{connectPage:()=>f});var a=n(198),i=n(566),s=n(519),d=n(69),l=n(990),c=n(655),r=n(113),o=n(906),u=n(51),p=n(920),m=n(396),b=n(757),v=n(873);const h=["run","bike","swim","walk","strength","mobility"],$=e=>({avatar:e.avatar,profile:{name:e.name}});function g(e){const t=e.with?.name??"Jemand",n=`${b.gu[e.sport]??e.sport} · ${e.durationMin} min · ${b.MK[e.intensity]?.label??""}${e.place?` · ${e.place}`:""}`;let i,d="";return"pending"===e.status&&"partner"===e.role?(i=(0,r.h5)("warning",`${t} lädt dich ein`),d=a.qy`<button type="button" class="btn btn-primary btn-sm" data-joint-accept="${e.id}">Zusagen</button>
      <button type="button" class="btn btn-sm" data-joint-decline="${e.id}">Absagen</button>`):"pending"===e.status?(i=a.qy`<span class="small muted">Wartet auf ${t}</span>`,d=a.qy`<button type="button" class="btn btn-ghost btn-sm" data-joint-cancel="${e.id}">Zurückziehen</button>`):"accepted"===e.status?(i=(0,r.h5)("good",`Mit ${t} vereinbart`),d=a.qy`<button type="button" class="btn btn-ghost btn-sm" data-joint-cancel="${e.id}">Absagen</button>`):i=a.qy`<span class="small muted">${"declined"===e.status?`${t} hat abgesagt`:"Abgesagt"}</span>`,a.qy`<li class="joint-row ${"pending"===e.status&&"partner"===e.role?"is-incoming":""} ${["declined","cancelled"].includes(e.status)?"is-off":""}" data-key="j${e.id}">
    ${(0,p.hi)($(e.with??{name:"?"}),{size:"sm"})}
    <div class="joint-main">
      <div class="row wrap" style="gap:8px"><span class="strong">${e.title}</span><span class="small muted tabular">${(e=>`${(0,s.n7)(e.date)===(0,s.jk)(e.date)?`${(0,s.dY)(e.date)}, ${(0,s.xA)(e.date)}`:(0,s.n7)(e.date)} · ${e.time} Uhr`)(e)}</span></div>
      <div class="tiny muted">${n}</div>
      ${e.note?a.qy`<div class="small mt-4">„${e.note}“</div>`:""}
    </div>
    <div class="joint-side">${i}<div class="row" style="gap:6px">${d}</div></div>
  </li>`}function y(e,t){return a.qy`<div class="share-list">${e.map(e=>a.qy`<label class="choice-card">
    <input type="checkbox" name="share" value="${e.key}" ${t.includes(e.key)?"checked":""}>
    <span><span class="title">${e.label}</span><br><span class="desc">${e.description}</span></span></label>`)}</div>`}async function f({query:e}){const t=(0,c.D5)("connect",a.qy`
    ${(0,c.Vr)({title:"Connect",lead:"Trainiere mit Freunden und zeig, was du teilen willst – die Freigaben legst du für jede Person einzeln fest.",actions:a.qy`<button type="button" class="btn btn-primary" data-invite>${(0,u.Kk)("plus","icon icon-sm")} Freund einladen</button>`})}
    <div data-accept></div>
    <div class="connect-grid">
      <div data-joint>${(0,r.CI)()}</div>
      <div data-friends></div>
    </div>`);let n;const f=()=>{(0,a.XX)((0,a.$)("[data-joint]",t),function(e){const t=[...e.joint].sort((e,t)=>("pending"===e.status&&"partner"===e.role?-1:0)-("pending"===t.status&&"partner"===t.role?-1:0)||e.date.localeCompare(t.date));return a.qy`<section class="card">
    <div class="card-header"><div><h2>Gemeinsame Trainings</h2><div class="sub">Nach der Zusage steht das Training bei euch beiden im Plan und im Kalender-Abo</div></div></div>
    ${t.length?a.qy`<ul class="joint-list">${t.map(g)}</ul>`:a.qy`<p class="small muted">${e.friends.length?"Noch nichts geplant. Wähle bei einem Freund „Gemeinsam trainieren“ – FitTrack schlägt Tage vor, an denen ihr beide könnt.":"Sobald du mit jemandem verbunden bist, könnt ihr hier Trainings verabreden."}</p>`}
  </section>`}(n)),(0,a.XX)((0,a.$)("[data-friends]",t),a.qy`<section class="section" style="margin-top:0">
      <div class="section-title"><h2>Freunde</h2><span class="tiny muted">${n.friends.length?`${n.friends.length} verbunden`:""}</span></div>
      ${n.friends.length?a.qy`<div class="friend-grid">${n.friends.map(e=>function(e,t){const n=((e,t)=>e.map(e=>t.find(t=>t.key===e)?.label).filter(Boolean))(e.theyShare,t);return a.qy`<article class="card friend-card" data-key="f${e.id}">
    <div class="friend-head">
      ${(0,p.hi)($(e),{size:"md"})}
      <div class="grow"><h3>${e.name}</h3><div class="tiny muted">Verbunden seit ${(0,s.Mi)(e.since.slice(0,10))}</div></div>
    </div>
    ${e.week?a.qy`<div class="friend-week"><span class="stat-value">${e.week.workouts}</span><span class="small muted">${1===e.week.workouts?"Training":"Trainings"} diese Woche · ${(0,s.bu)(e.week.minutes)} min</span></div>`:""}
    <div class="small muted">${n.length?`Teilt mit dir: ${n.join(", ")}`:"Teilt noch nichts mit dir"}</div>
    <div class="friend-actions">
      <button type="button" class="btn btn-primary btn-sm" data-joint-new="${e.id}">${(0,u.Kk)("calendar","icon icon-sm")} Gemeinsam trainieren</button>
      <button type="button" class="btn btn-sm" data-friend-view="${e.id}">Ansehen</button>
      <button type="button" class="btn btn-ghost btn-sm" data-friend-share="${e.id}">${(0,u.Kk)("lock","icon icon-sm")} Freigaben</button>
    </div>
  </article>`}(e,n.categories))}</div>`:a.qy`<div class="card">${(0,r.p$)({iconName:"users",title:"Noch niemand verbunden",text:"Lade jemanden mit einem Link ein. Ihr seht nur, was jeder von euch freigibt – Standard: Trainings und Trainingsplan.",action:a.qy`<button type="button" class="btn btn-primary" data-invite>${(0,u.Kk)("plus","icon icon-sm")} Freund einladen</button>`})}</div>`}
    </section>`)},k=async()=>{const e=t;n=await(0,i.Jt)("/connect"),(0,l.UU)(e,"[data-key]",e=>e.dataset.key,f)},w=e.get("code");if(w)try{const e=await(0,i.Jt)(`/connect/invite/${encodeURIComponent(w)}`);(0,a.XX)((0,a.$)("[data-accept]",t),a.qy`<section class="card accept-card">
        <div class="friend-head">${(0,p.hi)($(e.inviter),{size:"lg"})}
          <div><h2>${e.inviter.name} möchte sich mit dir verbinden</h2>
          <div class="small muted">${e.alreadyConnected?"Ihr seid schon verbunden.":"Wähle, was du teilst – das lässt sich jederzeit ändern."}</div></div></div>
        ${e.alreadyConnected?"":a.qy`<form class="form mt-16" id="accept-form">${y(e.categories,e.categories.filter(e=>e.defaultOn).map(e=>e.key))}
          <div data-error></div>
          <div class="row" style="justify-content:flex-end"><button type="button" class="btn" data-accept-later>Nicht jetzt</button>
            <button type="submit" class="btn btn-primary">Verbinden</button></div></form>`}
      </section>`);const n=(0,a.$)("#accept-form",t);n?.addEventListener("submit",async s=>{s.preventDefault(),await(0,o.S2)(n.querySelector("[type=submit]"),async()=>{try{await(0,i.bE)(`/connect/invite/${encodeURIComponent(w)}/accept`,{share:[].concat((0,a.Rc)(n).share??[])}),(0,o.oR)(`Du bist jetzt mit ${e.inviter.name} verbunden.`,"success"),(0,a.XX)((0,a.$)("[data-accept]",t),""),(0,d.NY)({}),await k()}catch(e){(0,o.KW)((0,a.$)("[data-error]",n),e)}})})}catch(e){(0,a.XX)((0,a.$)("[data-accept]",t),a.qy`<div class="notice notice-warning" style="margin-bottom:16px">${(0,r.h5)("warning","Einladung ungültig")}<p class="small muted">${e.message}</p></div>`)}try{n=await(0,i.Jt)("/connect")}catch(e){return void(0,a.XX)((0,a.$)("[data-joint]",t),a.qy`<p class="small muted">${e.message}</p>`)}return f(),t.addEventListener("click",async e=>{const l=t=>e.target.closest(t),c=e=>n.friends.find(t=>t.id===Number(e));try{if(l("[data-invite]")){const e=l("[data-invite]");await(0,o.S2)(e,async()=>function(e){const t=`${window.location.origin}${window.location.pathname}#/connect?code=${encodeURIComponent(e.code)}`,{dialog:n}=(0,o.qf)({title:"Freund einladen",subtitle:`Der Link gilt ${e.validDays} Tage und für eine Person`,content:a.qy`<div class="invite-box">
      <div class="qr-box">${(0,m.a)(t,{size:168,label:"QR-Code mit dem Einladungslink"})}</div>
      <div class="stack" style="gap:12px;min-width:0">
        <p class="small">Schick den Link an jemanden, mit dem du trainierst – oder lass den QR-Code scannen. Ihr seid verbunden,
          sobald die Person ihn öffnet und zustimmt. Was du teilst, legst du danach für jede Person einzeln fest.</p>
        <div class="input-group"><input class="input mono small" readonly value="${t}" aria-label="Einladungslink" data-invite-url></div>
        <div class="row wrap">
          <button type="button" class="btn btn-primary" data-copy-invite>${(0,u.Kk)("copy","icon icon-sm")} Link kopieren</button>
          ${navigator.share?a.qy`<button type="button" class="btn" data-share-invite>${(0,u.Kk)("send","icon icon-sm")} Teilen</button>`:""}
        </div>
      </div>
    </div>`,actions:a.qy`<button type="button" class="btn btn-ghost btn-danger" data-revoke-invite>Link zurückziehen</button><span style="margin-left:auto"></span>
      <button type="button" class="btn" data-close>Fertig</button>`,wide:!0});n.addEventListener("click",async e=>{if(e.target.closest("[data-copy-invite]"))try{await navigator.clipboard.writeText(t),(0,o.oR)("Link kopiert.","success")}catch{(0,a.$)("[data-invite-url]",n).select()}if(e.target.closest("[data-share-invite]")&&navigator.share({title:"FitTrack Connect",text:"Lass uns zusammen trainieren:",url:t}).catch(()=>{}),e.target.closest("[data-revoke-invite]"))try{await(0,i.yH)("/connect/invite"),(0,o.oR)("Link zurückgezogen. Er funktioniert nicht mehr."),n.close()}catch(e){(0,o.Kf)(e)}})}(await(0,i.bE)("/connect/invite")))}else if(l("[data-accept-later]"))(0,a.XX)((0,a.$)("[data-accept]",t),""),(0,d.NY)({});else if(l("[data-friend-share]"))!function(e,t,n){const{dialog:s,close:d}=(0,o.qf)({title:`Was ${e.name} sieht`,subtitle:"Gilt nur für diese Person. Nicht Freigegebenes verlässt den Server nicht.",content:a.qy`<form class="form" id="share-form">${y(t,e.iShare)}<div data-error></div></form>`,actions:a.qy`<button type="button" class="btn btn-ghost btn-danger" data-disconnect>Verbindung trennen</button><span style="margin-left:auto"></span>
      <button type="button" class="btn" data-close>Abbrechen</button><button type="submit" class="btn btn-primary" form="share-form">Speichern</button>`}),l=(0,a.$)("#share-form",s);l.addEventListener("submit",async t=>{t.preventDefault();const c=[].concat((0,a.Rc)(l).share??[]);await(0,o.S2)(s.querySelector("[form=share-form]"),async()=>{try{await(0,i.yJ)(`/connect/friends/${e.id}/share`,{share:c}),(0,o.oR)("Freigaben gespeichert.","success"),d(),n()}catch(e){(0,o.KW)((0,a.$)("[data-error]",l),e)}})}),s.querySelector("[data-disconnect]").addEventListener("click",async()=>{if(await(0,o.ZD)({title:`Verbindung mit ${e.name} trennen?`,text:"Ihr seht dann nichts mehr voneinander. Offene Einladungen werden zurückgezogen; vereinbarte Trainings bleiben in euren Plänen.",confirmLabel:"Trennen",danger:!0}))try{await(0,i.yH)(`/connect/friends/${e.id}`),(0,o.oR)(`Verbindung mit ${e.name} getrennt.`),d(),n()}catch(e){(0,o.Kf)(e)}})}(c(l("[data-friend-share]").dataset.friendShare),n.categories,k);else if(l("[data-friend-view]")){const e=c(l("[data-friend-view]").dataset.friendView),{body:t}=(0,o.qf)({title:e.name,content:(0,r.CI)(),wide:!0});(0,a.XX)(t,function(e){const t=e.data,n=[];if(t.activity){const e=t.activity,i=Math.max(1,...e.weeklyMinutes);n.push(a.qy`<section class="share-block"><h3>Trainings, letzte 4 Wochen</h3>
      <div class="row wrap" style="gap:24px">
        <div><div class="stat-value">${e.workouts}</div><div class="tiny muted">Trainings</div></div>
        <div><div class="stat-value">${(0,s.bu)(e.minutes)}<span class="unit">min</span></div><div class="tiny muted">Zeit</div></div>
        ${e.km?a.qy`<div><div class="stat-value">${(0,s.bu)(e.km,1)}<span class="unit">km</span></div><div class="tiny muted">Strecke</div></div>`:""}
        <div><div class="stat-value">${e.streakWeeks}<span class="unit">Wo.</span></div><div class="tiny muted">Serie (Rekord ${e.bestStreakWeeks})</div></div>
      </div>
      <div class="week-bars mt-12" role="img" aria-label="Trainingsminuten der letzten vier Wochen: ${e.weeklyMinutes.join(", ")}">
        ${e.weeklyMinutes.map((e,t)=>a.qy`<div><span style="height:${Math.round(e/i*100)}%"></span><span class="tiny muted">${["vor 3 Wo.","vor 2 Wo.","Vorwoche","diese Woche"][t]}</span></div>`)}
      </div>
      ${e.recent.length?a.qy`<ul class="steps-list mt-12">${e.recent.map(e=>a.qy`<li><span>${(0,r.qe)(e.sport)} ${e.title??b.gu[e.sport]} <span class="tiny muted">${(0,s.xA)(e.date)}</span></span>
        <span class="dur">${e.durationMin?`${(0,s.bu)(e.durationMin)} min`:""}${e.distanceKm?` · ${(0,s.bu)(e.distanceKm,1)} km`:""}</span></li>`)}</ul>`:""}
    </section>`)}if(t.plan&&n.push(a.qy`<section class="share-block"><h3>Geplant, nächste zwei Wochen</h3>
      ${t.plan.length?a.qy`<ul class="steps-list">${t.plan.map(e=>a.qy`<li><span>${(0,r.qe)(e.sport)} ${e.title} <span class="tiny muted">${(0,s.dY)(e.date)} ${(0,s.xA)(e.date)}${e.time?` · ${e.time}`:""}</span></span>
        <span class="dur">${(0,s.bu)(e.durationMin)} min · ${b.MK[e.intensity]?.label??""}</span></li>`)}</ul>`:a.qy`<p class="small muted">Nichts geplant.</p>`}
    </section>`),t.energy&&n.push(a.qy`<section class="share-block"><h3>Energielevel heute</h3>
      <div class="row" style="gap:16px"><span class="stat-value">${t.energy.current}<span class="unit">/100</span></span><span class="small muted">${t.energy.label}</span></div>
      <div class="mt-8">${(0,r.K7)(t.energy.current,{label:`Energielevel ${t.energy.current} von 100`})}</div></section>`),t.body){const e=t.body;n.push(a.qy`<section class="share-block"><h3>Körperwerte</h3><table class="table"><tbody>
      ${e.weight?a.qy`<tr><td class="muted">Gewicht</td><td class="num">${(0,s.bu)(e.weight.value,1)} kg <span class="tiny muted">${(0,s.xA)(e.weight.date)}</span></td></tr>`:""}
      ${e.resting_hr?a.qy`<tr><td class="muted">Ruhepuls</td><td class="num">${(0,s.bu)(e.resting_hr.value)} bpm</td></tr>`:""}
      ${e.vo2max?a.qy`<tr><td class="muted">VO2max</td><td class="num">${(0,s.bu)(e.vo2max.value,1)}</td></tr>`:""}
      ${e.fitnessAge?a.qy`<tr><td class="muted">Fitnessalter</td><td class="num">${e.fitnessAge.value} (tatsächlich ${e.fitnessAge.actualAge})</td></tr>`:""}
    </tbody></table>${e.weight||e.resting_hr||e.vo2max?"":a.qy`<p class="small muted">Noch keine Werte.</p>`}</section>`)}if(t.nutrition){const e=t.nutrition.battery;n.push(a.qy`<section class="share-block"><h3>Ernährung</h3>
      <p class="small">Heute ${(0,s.bu)(e.intake)} von ${(0,s.bu)(e.target)} kcal · diese Woche an ${t.nutrition.loggedDays} von 7 Tagen erfasst</p>
      ${(0,r.K7)(e.target?e.intake/e.target*100:0,{thin:!0,label:`${(0,s.bu)(e.intake)} von ${(0,s.bu)(e.target)} kcal`})}</section>`)}return a.qy`
    <div class="friend-head" style="margin-bottom:16px">${(0,p.hi)($(e),{size:"lg"})}
      <div><h2>${e.name}</h2><div class="small muted">Verbunden seit ${(0,s.Mi)(e.since.slice(0,10))}</div></div></div>
    ${n.length?a.qy`<div class="stack" style="gap:20px">${n}</div>`:(0,r.p$)({iconName:"lock",title:"Noch nichts geteilt",text:`${e.name} teilt im Moment keine Daten mit dir.`})}`}(await(0,i.Jt)(`/connect/friends/${e.id}`)))}else if(l("[data-joint-new]"))!function(e,t){let n="run",d=null;const{dialog:l,close:c,body:p}=(0,o.qf)({title:`Mit ${e.name} trainieren`,subtitle:"FitTrack schlägt Tage vor, an denen ihr beide könnt – bei Sport draußen mit dem Wetter an deinem Ort",wide:!0,content:"",actions:a.qy`<button type="button" class="btn" data-close>Abbrechen</button><button type="submit" class="btn btn-primary" form="joint-form">${(0,u.Kk)("send","icon icon-sm")} Einladung senden</button>`}),m=(0,v.dR)(),$=()=>d?a.qy`${d.friendSharesPlan?"":a.qy`<p class="tiny muted">${e.name} teilt den Trainingsplan nicht – die Vorschläge berücksichtigen nur deinen Plan.</p>`}
      ${d.calendar?"":a.qy`<p class="tiny muted">Tipp: Mit <a href="#/profile?section=calendar">verbundenem Kalender</a> schlägt FitTrack auch eine Uhrzeit vor, zu der ihr frei seid.</p>`}
      <div class="slot-list" role="radiogroup" aria-label="Vorgeschlagene Tage">${d.suggestions.map((e,t)=>a.qy`<label class="choice-card slot">
        <input type="radio" name="slot" value="${e.date}" data-time="${e.time}" ${0===t?"checked":""}>
        <span class="slot-date"><span class="strong">${(0,s.dY)(e.date)}</span><span class="tiny muted">${(0,s.xA)(e.date)}</span></span>
        <span class="slot-why small">${e.reasons.join(" · ")||"Frei"}</span>
        ${e.weather?a.qy`<span class="slot-wx small tabular" title="${e.weather.label}">${(0,u.Kk)(e.weather.icon,"icon icon-sm")} ${e.weather.tMax}°</span>`:a.qy`<span></span>`}
      </label>`)}
      <label class="choice-card slot"><input type="radio" name="slot" value="other">
        <span class="slot-date"><span class="strong">Anderer</span><span class="tiny muted">Tag</span></span>
        <input class="input" type="date" name="otherDate" min="${m}" aria-label="Anderes Datum"></label></div>`:(0,r.CI)("Sucht passende Tage …",{size:"sm"}),g=()=>{const e=(0,a.$)("[name=slot]:checked",p);e?.dataset.time&&((0,a.$)("[name=time]",p).value=e.dataset.time)},y=async()=>{d=null,(0,a.XX)((0,a.$)("[data-slots]",p),$());try{d=await(0,i.Jt)(`/connect/friends/${e.id}/suggestions${(0,i.P)({sport:n})}`),(0,a.XX)((0,a.$)("[data-slots]",p),$()),g()}catch(e){(0,o.KW)((0,a.$)("[data-error]",p),e)}};(0,a.XX)(p,a.qy`<form class="form" id="joint-form">
    <div class="field"><span class="label">Sportart</span>
      <div class="segmented" role="radiogroup" aria-label="Sportart">${h.map(e=>a.qy`<label><input type="radio" name="sport" value="${e}" ${e===n?"checked":""}>${b.gu[e]}</label>`)}</div></div>
    <div class="field"><span class="label">Wann</span><div data-slots>${$()}</div></div>
    <div class="form-row form-row-3">
      <div class="field"><label for="jt-time">Uhrzeit</label><input class="input" id="jt-time" type="time" name="time" value="18:30" required></div>
      <div class="field"><label for="jt-dur">Dauer</label><div class="input-group"><input class="input" id="jt-dur" type="number" name="durationMin" min="10" max="300" step="5" value="60" required><span class="unit">min</span></div></div>
      <div class="field"><label for="jt-int">Intensität</label><select class="select" id="jt-int" name="intensity">${["locker","mittel","hart"].map(e=>a.qy`<option value="${e}" ${"locker"===e?"selected":""}>${b.MK[e].label}</option>`)}</select></div>
    </div>
    <div class="form-row">
      <div class="field"><label for="jt-title">Titel <span class="muted">(optional)</span></label><input class="input" id="jt-title" name="title" maxlength="60" placeholder="z. B. Sonntagsrunde"></div>
      <div class="field"><label for="jt-place">Treffpunkt <span class="muted">(optional)</span></label><input class="input" id="jt-place" name="place" maxlength="80" placeholder="z. B. Parkeingang Nord"></div>
    </div>
    <div class="field"><label for="jt-note">Nachricht <span class="muted">(optional)</span></label><input class="input" id="jt-note" name="note" maxlength="200"></div>
    <div data-error></div></form>`),y(),p.addEventListener("change",e=>{"sport"===e.target.name&&(n=e.target.value,y()),"slot"===e.target.name&&g(),"otherDate"===e.target.name&&((0,a.$)("[name=slot][value=other]",p).checked=!0)}),p.addEventListener("submit",async n=>{n.preventDefault();const s=(0,a.$)("#joint-form",p),d=(0,a.Rc)(s),r="other"===d.slot?d.otherDate:d.slot;r?await(0,o.S2)(l.querySelector("[form=joint-form]"),async()=>{try{await(0,i.bE)("/connect/joint",{friendshipId:e.id,date:r,time:d.time,sport:d.sport,durationMin:Number(d.durationMin),intensity:d.intensity,title:d.title||void 0,place:d.place||void 0,note:d.note||void 0}),(0,o.oR)(`Einladung an ${e.name} gesendet.`,"success"),c(),t()}catch(e){(0,o.KW)((0,a.$)("[data-error]",s),e)}}):(0,o.KW)((0,a.$)("[data-error]",s),new Error("Bitte einen Tag wählen."))})}(c(l("[data-joint-new]").dataset.jointNew),k);else if(l("[data-joint-accept]")){const e=l("[data-joint-accept]");await(0,o.S2)(e,async()=>{await(0,i.bE)(`/connect/joint/${e.dataset.jointAccept}/accept`),(0,o.oR)("Zugesagt – das Training steht jetzt in deinem Plan.","success"),await k()})}else if(l("[data-joint-decline]"))await(0,i.bE)(`/connect/joint/${l("[data-joint-decline]").dataset.jointDecline}/decline`),(0,o.oR)("Abgesagt."),await k();else if(l("[data-joint-cancel]")){const e=l("[data-joint-cancel]").dataset.jointCancel;if(!await(0,o.ZD)({title:"Training absagen?",text:"Es verschwindet aus beiden Plänen. Dein Gegenüber bekommt Bescheid.",confirmLabel:"Absagen",danger:!0}))return;await(0,i.bE)(`/connect/joint/${e}/cancel`),(0,o.oR)("Training abgesagt."),await k()}}catch(e){(0,o.Kf)(e)}}),()=>{}}}}]);