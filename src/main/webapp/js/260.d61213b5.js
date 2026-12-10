"use strict";(self.webpackChunkfittrack_frontend=self.webpackChunkfittrack_frontend||[]).push([[260],{260(e,t,a){a.r(t),a.d(t,{insightsPage:()=>k});var n=a(198),s=a(566),i=a(519),l=a(990),r=a(655),c=a(113),o=a(906),d=a(51),u=a(525),m=a(873);const p={good:"good",warning:"warning",info:"neutral"},g={caffeine:"coffee",caffeine_late:"coffee",alcohol:"wine",stress:"zap",mood:"smile",screen:"smartphone",late_meal:"utensils",outdoors:"sun",relax:"leaf",soreness:"dumbbell"},h={recovery:"battery",sleep:"bed",hrv:"heart",restingHr:"pulse"};function b(e,t="sm"){return n.qy`<span class="pattern-icons pattern-${t}" aria-hidden="true">
    <span class="pattern-icon">${(0,d.Kk)((e=>g[e.factorTemplate]??"list")(e),"icon icon-sm")}</span>${(0,d.Kk)("arrow-right","icon icon-xs pattern-arrow")}<span class="pattern-icon">${(0,d.Kk)((e=>h[e.outcome.key]??g[e.outcomeTemplate]??"list")(e),"icon icon-sm")}</span></span>`}const v=new Set(["moon","pulse","heart","utensils","calendar","activity"]),$={collecting:e=>`Noch ${e.needed-e.days} ${e.needed-e.days===1?"Tag":"Tage"} bis zur ersten Auswertung`,one_sided:()=>"Antworten fast immer gleich – für einen Vergleich braucht es beide Seiten",no_pattern:()=>"Geprüft: kein klarer Zusammenhang",found:e=>`${e.patterns} ${e.patterns,"Muster"} gefunden`};function f(e,t){return n.qy`<span class="ci-strength" role="img" aria-label="${t}">${[1,2,3].map(t=>n.qy`<span class="${t<=e?"on":""}"></span>`)}</span>`}function y(e){return n.qy`<li class="ci-q" data-q="${e.id}" data-type="${e.type}" data-answered="${String(null!=e.answer)}">
    <div class="ci-q-head">
      <span class="ci-q-text">${e.text}</span>
      <button type="button" class="btn btn-ghost btn-icon btn-sm ci-clear" data-clear aria-label="Antwort auf „${e.label}“ entfernen" title="Antwort entfernen">${(0,d.Kk)("x","icon icon-sm")}</button>
    </div>
    ${"scale"===e.type?function(e){const t=null==e.answer,a=t?Math.round((e.min+e.max)/2):e.answer,s=(a-e.min)/(e.max-e.min)*100;return n.qy`<div class="ci-scale ${t?"is-empty":""}" style="--pct:${s}%">
    <div class="ci-scale-row">
      <input type="range" class="ci-range" min="${e.min}" max="${e.max}" step="1" value="${a}"
        aria-label="${e.text}" aria-valuetext="${t?"nicht beantwortet":a}">
      <output class="ci-readout mono" aria-hidden="true">${t?"–":a}</output>
    </div>
    <div class="ci-scale-labels tiny muted"><span>${e.min}${e.lowLabel?` · ${e.lowLabel}`:""}</span><span>${e.highLabel?`${e.highLabel} · `:""}${e.max}</span></div>
  </div>`}(e):function(e){const t=e.answer;return n.qy`<div class="ci-toggle" role="radiogroup" aria-label="${e.text}" data-value="${null==t?"":1===t?"yes":"no"}">
    <span class="ci-thumb" aria-hidden="true"></span>
    <button type="button" role="radio" aria-checked="${String(1===t)}" data-answer="1">Ja</button>
    <button type="button" role="radio" aria-checked="${String(0===t)}" data-answer="0">Nein</button>
  </div>`}(e)}
  </li>`}function w(e){return n.qy`<article class="pattern-card pattern-${p[e.level]??"neutral"}" data-pattern="${e.id}">
    <div class="pattern-head">${b(e,"md")}<span class="small strong">${e.title}</span></div>
    <div class="pattern-figure"><span class="pattern-value">${e.value}<span class="unit">${e.unit}</span></span>
      <span class="small muted">${e.caption}</span></div>
    <details class="pattern-details">
      <summary class="btn btn-sm btn-ghost">Details ${(0,d.Kk)("chevron-down","icon icon-sm")}</summary>
      <p class="small">${e.text}</p>
      <div class="row tiny muted mt-8" style="gap:6px">${f(e.strength,e.confidence)}${e.confidence}</div>
    </details>
  </article>`}function q(e,t){const a=new Map(t.questions.map(e=>[e.questionId,e]));return n.qy`<section class="card">
    <div class="card-header">
      <div><h2>Deine Fragen</h2><div class="sub">${e.questions.length} von höchstens ${e.maxQuestions} · pausierte Fragen erscheinen nicht im Check-in</div></div>
      <button type="button" class="btn btn-sm" data-add-question ${e.questions.length>=e.maxQuestions?"disabled":""}>${(0,d.Kk)("plus","icon icon-sm")} Frage</button>
    </div>
    ${e.questions.length?n.qy`<ul class="ci-manage">${e.questions.map((t,s)=>{const i=a.get(t.id),l=i?Math.min(100,i.days/i.needed*100):0;return n.qy`<li data-manage="${t.id}" class="${t.active?"":"is-paused"}">
        <div class="ci-manage-main">
          <div class="row" style="gap:8px"><span class="strong">${t.label}</span><span class="badge">${"scale"===t.type?`Skala ${t.min}–${t.max}`:"Ja/Nein"}</span>${t.active?"":n.qy`<span class="badge">Pausiert</span>`}</div>
          <div class="tiny muted">${t.text}</div>
          ${i?n.qy`<div class="ci-manage-state tiny ${"found"===i.state?"strong":"muted"}">
            ${"collecting"===i.state?(0,c.K7)(l,{thin:!0,neutral:!0,label:`${i.days} von ${i.needed} Tagen`}):""}
            <span>${$[i.state]?.(i)??""}${"collecting"!==i.state?` · ${i.days} Tage beantwortet`:""}</span></div>`:""}
        </div>
        <div class="ci-manage-actions">
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-move="-1" ${0===s?"disabled":""} aria-label="„${t.label}“ nach oben">${(0,d.Kk)("chevron-up","icon icon-sm")}</button>
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-move="1" ${s===e.questions.length-1?"disabled":""} aria-label="„${t.label}“ nach unten">${(0,d.Kk)("chevron-down","icon icon-sm")}</button>
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-edit aria-label="„${t.label}“ bearbeiten">${(0,d.Kk)("edit","icon icon-sm")}</button>
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-toggle-active aria-label="„${t.label}“ ${t.active?"pausieren":"fortsetzen"}">${(0,d.Kk)(t.active?"pause":"play","icon icon-sm")}</button>
          <button type="button" class="btn btn-ghost btn-icon btn-sm" data-delete aria-label="„${t.label}“ löschen">${(0,d.Kk)("trash","icon icon-sm")}</button>
        </div>
      </li>`})}</ul>`:n.qy`<p class="small muted">Noch keine Fragen. Starte mit einer Vorlage oder einer eigenen Frage.</p>`}
  </section>`}function x({templates:e,question:t}){return new Promise(a=>{const i=Boolean(t),l="scale"===t?.type,{dialog:r,close:c}=(0,o.qf)({title:i?"Frage bearbeiten":"Frage hinzufügen",subtitle:i?"Die Art der Frage bleibt, damit die bisherigen Antworten weiter passen.":"Eine Vorlage antippen oder eine eigene Frage formulieren",content:n.qy`<form class="form" id="question-form">
        ${!i&&e.length?n.qy`<div class="field"><span class="label">Vorlagen</span>
          <div class="ci-template-chips">${e.map(e=>n.qy`<button type="button" class="btn btn-sm" data-template="${e.id}">${e.label}<span class="tiny muted">${"scale"===e.type?`${e.min}–${e.max}`:"Ja/Nein"}</span></button>`)}</div></div>
          <div class="ci-divider tiny muted"><span>oder eigene Frage</span></div>`:""}
        <div class="field"><label for="cq-text">Frage</label>
          <input class="input" id="cq-text" name="text" maxlength="120" required value="${t?.text??""}" placeholder="z. B. Hast du heute Koffein getrunken?"></div>
        <div class="field"><label for="cq-label">Kurzname</label>
          <input class="input" id="cq-label" name="label" maxlength="28" required value="${t?.label??""}" placeholder="z. B. Koffein">
          <span class="hint">So heißt die Frage in den Auswertungen</span></div>
        ${i?"":n.qy`<div class="field"><span class="label">Art</span>
          <div class="segmented" role="radiogroup" aria-label="Art der Frage">
            <label><input type="radio" name="type" value="yes_no" checked>Ja / Nein</label>
            <label><input type="radio" name="type" value="scale">Skala</label>
          </div></div>`}
        <div class="ci-scale-fields" ${i&&l?"":"hidden"}>
          ${i?"":n.qy`<div class="form-row">
            <div class="field"><label for="cq-min">Von</label><input class="input" id="cq-min" name="min" type="number" min="0" max="9" value="1"></div>
            <div class="field"><label for="cq-max">Bis</label><input class="input" id="cq-max" name="max" type="number" min="2" max="10" value="10"></div>
          </div>`}
          <div class="form-row mt-12">
            <div class="field"><label for="cq-low">Beschriftung links</label><input class="input" id="cq-low" name="lowLabel" maxlength="20" value="${t?.lowLabel??""}" placeholder="z. B. kaum"></div>
            <div class="field"><label for="cq-high">Beschriftung rechts</label><input class="input" id="cq-high" name="highLabel" maxlength="20" value="${t?.highLabel??""}" placeholder="z. B. sehr viel"></div>
          </div>
        </div>
        <div data-error></div></form>`,actions:n.qy`<button class="btn" type="button" data-close>Abbrechen</button><button class="btn btn-primary" type="submit" form="question-form">${i?"Speichern":"Hinzufügen"}</button>`,onClose:()=>a(null)}),d=(0,n.$)("#question-form",r),u=(0,n.$)(".ci-scale-fields",d);d.addEventListener("change",e=>{"type"===e.target.name&&(u.hidden="scale"!==e.target.value)});const m=async(e,l)=>{await(0,o.S2)(l,async()=>{try{const n=i?await(0,s.F6)(`/insights/questions/${t.id}`,e):await(0,s.bE)("/insights/questions",e);a(n.question),c()}catch(e){(0,o.KW)((0,n.$)("[data-error]",d),e)}})};d.addEventListener("click",e=>{const t=e.target.closest("[data-template]");t&&m({template:t.dataset.template},t)}),d.addEventListener("submit",e=>{e.preventDefault();const t=(0,n.Rc)(d),a={text:t.text,label:t.label};i||(a.type=t.type),(i?l:"scale"===t.type)&&(i||(a.min=Number(t.min),a.max=Number(t.max)),a.lowLabel=t.lowLabel||null,a.highLabel=t.highLabel||null),m(a,r.querySelector("[form=question-form]"))}),(i?d.text:d.querySelector("[data-template]")??d.text).focus()})}async function k({query:e}){const t=(0,m.dR)();let a,p,g,h=e.get("date")&&e.get("date")<=t?e.get("date"):t;const $=(0,r.D5)("insights",n.qy`
    ${(0,r.Vr)({title:"Insights",lead:"Ein paar Fragen am Abend, und FitTrack findet heraus, was deinen Schlaf, deine HRV und deine Erholung am nächsten Morgen beeinflusst."})}
    <div class="ci-top">
      <section class="card ci-card" data-checkin>${(0,c.CI)()}</section>
      <div class="stack" style="gap:16px;min-width:0"><div data-hero></div><div data-general></div></div>
    </div>
    <div data-patterns></div>
    <div class="section" data-questions></div>`);(0,u.xi)($);const k={checkin:(0,n.$)("[data-checkin]",$),hero:(0,n.$)("[data-hero]",$),patterns:(0,n.$)("[data-patterns]",$),questions:(0,n.$)("[data-questions]",$),general:(0,n.$)("[data-general]",$)},A=()=>(0,n.XX)(k.checkin,function(e,t){const a=e.date>e.earliest,s=e.date<e.today,l=n.qy`
    <div class="card-header">
      <div><h2>Check-in</h2><div class="sub">${function(e){const t=(0,i.n7)(e.date,e.today);return"Heute"===t||"Gestern"===t?`${t}, ${(0,i.jk)(e.date)}`:t}(e)}</div></div>
      <div class="row" style="gap:4px">
        <button type="button" class="btn btn-ghost btn-icon btn-sm" data-day="-1" ${a?"":"disabled"} aria-label="Vorheriger Tag">${(0,d.Kk)("chevron-left","icon icon-sm")}</button>
        <button type="button" class="btn btn-ghost btn-icon btn-sm" data-day="1" ${s?"":"disabled"} aria-label="Nächster Tag">${(0,d.Kk)("chevron-right","icon icon-sm")}</button>
      </div>
    </div>`;return e.total?n.qy`${l}
    <div class="row-between ci-progress-row">
      <span class="small muted" data-progress-text>${e.answered} von ${e.total} beantwortet</span>
      <span class="tiny muted" data-saved aria-live="polite"></span>
    </div>
    <div data-progress>${(0,c.K7)(e.answered/e.total*100,{thin:!0,label:`${e.answered} von ${e.total} Fragen beantwortet`})}</div>
    <ol class="ci-list">${e.questions.map(y)}</ol>
    <p class="tiny muted mt-12" data-done-hint>${e.answered===e.total?"Alles beantwortet. Deine Antworten fließen morgen früh zusammen mit Schlaf und Erholung in die Auswertung ein.":"Antworten werden sofort gespeichert. Am besten abends, wenn der Tag gelaufen ist."}</p>
    <p class="tiny muted mt-4">Unterwegs? Der Telegram-Bot fragt dich abends per Knopfdruck, mit /checkin jederzeit.
      <a href="#/profile?section=telegram">Erinnerung einrichten</a></p>`:n.qy`${l}
      <div class="ci-empty">
        <p class="small">Wähle ein paar Fragen, die du jeden Abend kurz beantwortest. Nach zwei Wochen zeigt FitTrack, was davon mit deiner Erholung zusammenhängt.</p>
        <div class="ci-template-chips mt-12">${t.slice(0,6).map(e=>n.qy`<button type="button" class="btn btn-sm" data-add-template="${e.id}">${(0,d.Kk)("plus","icon icon-sm")} ${e.label}</button>`)}</div>
        <button type="button" class="btn btn-ghost btn-sm mt-8" data-add-question>Eigene Frage</button>
      </div>`}(a,g.templates)),K=()=>{const[e,...t]=p.patterns;var a,s;(0,n.XX)(k.hero,e?(a=e,n.qy`<section class="card ci-hero">
    <div class="card-header">
      <div class="row" style="gap:12px;align-items:flex-start">${b(a,"md")}<div><h2>${a.title}</h2><div class="sub">Stärkster Zusammenhang der letzten 90 Tage</div></div></div>
      ${(0,u.yW)("insights")}
    </div>
    <div class="ci-hero-figure">
      <span class="stat-hero">${a.value}<span class="unit">${a.unit}</span></span>
      ${(0,c.h5)("info"===a.level?"good":a.level,"good"===a.level?"Hilft dir":"warning"===a.level?"Kostet Erholung":"Auffällig")}
    </div>
    <p class="ci-hero-text">${a.text}</p>
    ${function(e){const t=e.groups.flatMap(e=>e.values);let a=Math.min(...t),s=Math.max(...t);const l=.06*(s-a)||1;a-=l,s+=l;const r=e=>(e-a)/(s-a)*100,c="h"===e.outcome.unit||"bpm"===e.outcome.unit||"question"===e.outcome.key?1:0;return n.qy`<div class="strip" role="img" aria-label="${e.groups.map(t=>`${t.label}: Durchschnitt ${(0,i.bu)(t.mean,c)} ${e.outcome.unit}, ${t.n} Tage`).join("; ")}">
    ${e.groups.map((t,a)=>{return n.qy`<div class="strip-lane ${0===a?"is-focus":""}">
      <span class="strip-label small">${e.compare?.[a]?.label??t.label}<span class="tiny muted"> · ${t.n} Tage</span></span>
      <div class="strip-track">
        ${s=(e=>{const t=new Map,a=e.map(e=>{const a=Math.round(r(e)/1.4),n=t.get(a)??0;return t.set(a,n+1),0===n?0:(n%2?-1:1)*Math.ceil(n/2)}),n=Math.max(1,...a.map(Math.abs)),s=Math.min(9,22/n);return a.map(e=>e*s)})(t.values),t.values.map((e,t)=>n.qy`<span class="strip-dot" style="left:${r(e)}%;--y:${s[t]}px"></span>`)}
        <span class="strip-mean" style="left:${r(t.mean)}%"><span class="mono">Ø ${(0,i.bu)(t.mean,c)}</span></span>
      </div>
    </div>`;var s})}
    <div class="strip-axis tiny muted mono"><span>${(0,i.bu)(a+l,c)}</span><span>${e.outcome.label}${e.outcome.unit?` (${e.outcome.unit})`:""}${e.outcome.nextDay?", am nächsten Morgen":""}</span><span>${(0,i.bu)(s-l,c)}</span></div>
  </div>`}(a)}
    <div class="row mt-12 tiny muted" style="gap:8px">${f(a.strength,a.confidence)}<span>${a.confidence}</span></div>
  </section>`):function(e){const t=e.questions.filter(e=>"collecting"!==e.state).length;return n.qy`<section class="card ci-hero">
    <div class="card-header"><div><h2>Muster</h2><div class="sub">Aus deinen Antworten und deinen Körperdaten</div></div>${(0,u.yW)("insights")}</div>
    ${(0,c.p$)({iconName:"scatter",title:t?"Noch kein klarer Zusammenhang":"Noch zu wenige Tage",text:t?"Deine Antworten unterscheiden sich bisher nicht deutlich genug in Schlaf, HRV oder Erholung. Mit jedem Tag wird die Auswertung genauer.":`Ab ${e.method.minDays} beantworteten Tagen je Frage sucht FitTrack nach Mustern. Schlaf-, HRV- oder Pulswerte braucht es dafür auch.`})}
  </section>`}(p)),(0,n.XX)(k.patterns,t.length?n.qy`<section class="section">
      <div class="section-title"><h2>Weitere Muster</h2><span class="tiny muted">${p.tested} Vergleiche geprüft, ${p.patterns.length} auffällig</span></div>
      <div class="pattern-grid">${t.map(w)}</div></section>`:""),(0,n.XX)(k.questions,q(g,p)),(0,n.XX)(k.general,(s=p.general,n.qy`<section class="card">
    <div class="card-header"><div><h2>Ohne Fragebogen</h2><div class="sub">Zusammenhänge aus Schlaf, Puls, Training und Ernährung der letzten ${s.days} Tage</div></div></div>
    ${s.insights.length?n.qy`<div class="stack" style="gap:12px">${s.insights.map(e=>n.qy`
      <article class="ci-general">
        <span class="ci-general-icon">${(0,d.Kk)(v.has(e.icon)?e.icon:"info","icon icon-sm")}</span>
        <div><strong class="small">${e.title}</strong><p class="small muted">${e.text}</p></div>
      </article>`)}</div>`:n.qy`<p class="small muted">${s.hint}</p>`}
  </section>`))};async function F(){a=await(0,s.Jt)(`/insights/checkin${(0,s.P)({date:h})}`),A()}async function S(){[p,g]=await Promise.all([(0,s.Jt)(`/insights${(0,s.P)({date:t})}`),(0,s.Jt)("/insights/questions")]),K()}try{[a,p,g]=await Promise.all([(0,s.Jt)(`/insights/checkin${(0,s.P)({date:h})}`),(0,s.Jt)(`/insights${(0,s.P)({date:t})}`),(0,s.Jt)("/insights/questions")])}catch(e){return void(0,n.XX)(k.checkin,n.qy`<p class="small muted">${e.message}</p>`)}let T;async function E(e,t){const i=a.questions.find(t=>t.id===e),l=i.answer;i.answer=t,(()=>{a.answered=a.questions.filter(e=>null!=e.answer).length;const e=(0,n.$)("[data-progress-text]",k.checkin);if(!e)return;e.textContent=`${a.answered} von ${a.total} beantwortet`;const t=(0,n.$)("[data-progress] .meter",k.checkin);t.setAttribute("aria-valuenow",Math.round(a.answered/a.total*100)),t.firstElementChild.style.width=a.answered/a.total*100+"%",(0,n.$)("[data-done-hint]",k.checkin).textContent=a.answered===a.total?"Alles beantwortet. Deine Antworten fließen morgen früh zusammen mit Schlaf und Erholung in die Auswertung ein.":"Antworten werden sofort gespeichert. Am besten abends, wenn der Tag gelaufen ist."})();try{await(0,s.yJ)("/insights/checkin",{date:h,answers:[{questionId:e,value:t}]}),(e=>{const t=(0,n.$)("[data-saved]",k.checkin);t&&(t.textContent=e,clearTimeout(T),T=setTimeout(()=>{t.textContent=""},1600))})(null==t?"Entfernt":"Gespeichert")}catch(e){i.answer=l,A(),(0,o.Kf)(e)}}A(),K();const L=(e,t)=>{const a=(0,n.$)(".ci-toggle",e);a.dataset.value=null==t?"":1===t?"yes":"no",a.querySelectorAll("[role=radio]").forEach(e=>e.setAttribute("aria-checked",String(Number(e.dataset.answer)===t))),e.dataset.answered=String(null!=t)};async function N(){const e=await x({templates:g.templates});e&&((0,o.oR)(`„${e.label}“ steht ab jetzt im Check-in.`,"success"),await Promise.all([F(),S()]).catch(o.Kf))}k.checkin.addEventListener("click",async e=>{const t=e.target.closest("[data-day]");if(t){const e=(0,m.fi)(h,Number(t.dataset.day));if(e>a.today||e<a.earliest)return;return h=e,void await F().catch(o.Kf)}const i=e.target.closest("[data-add-template]");if(i)return void await(0,o.S2)(i,async()=>{try{await(0,s.bE)("/insights/questions",{template:i.dataset.addTemplate}),await Promise.all([F(),S()])}catch(e){(0,o.Kf)(e)}});if(e.target.closest("[data-add-question]"))return void N();const l=e.target.closest("[data-q]");if(!l)return;const r=Number(l.dataset.q),c=a.questions.find(e=>e.id===r),d=e.target.closest("[data-answer]");if(d){const e=Number(d.dataset.answer);if(c.answer===e)return;return L(l,e),void E(r,e)}e.target.closest("[data-clear]")&&("scale"===c.type?((e,t,a)=>{const s=(0,n.$)(".ci-scale",e),i=(0,n.$)(".ci-range",e);s.classList.toggle("is-empty",!0);const l=Math.round((a.min+a.max)/2);i.value=l,s.style.setProperty("--pct",(l-a.min)/(a.max-a.min)*100+"%"),(0,n.$)(".ci-readout",e).textContent="–",i.setAttribute("aria-valuetext","nicht beantwortet"),e.dataset.answered=String(!1)})(l,0,c):L(l,null),E(r,null))}),k.checkin.addEventListener("input",e=>{if(!e.target.matches(".ci-range"))return;const t=e.target.closest("[data-q]"),s=a.questions.find(e=>e.id===Number(t.dataset.q)),i=Number(e.target.value),l=(0,n.$)(".ci-scale",t);l.classList.remove("is-empty"),l.style.setProperty("--pct",(i-s.min)/(s.max-s.min)*100+"%"),(0,n.$)(".ci-readout",t).textContent=i,e.target.setAttribute("aria-valuetext",String(i)),t.dataset.answered="true"}),k.checkin.addEventListener("change",e=>{if(!e.target.matches(".ci-range"))return;const t=e.target.closest("[data-q]"),n=Number(t.dataset.q),s=Number(e.target.value);a.questions.find(e=>e.id===n).answer!==s&&E(n,s)}),k.questions.addEventListener("click",async e=>{if(e.target.closest("[data-add-question]"))return void N();const t=e.target.closest("[data-manage]");if(!t)return;const a=Number(t.dataset.manage),i=g.questions.find(e=>e.id===a),r=e.target.closest("[data-move]");try{if(r){const e=g.questions.map(e=>e.id),t=e.indexOf(a),i=t+Number(r.dataset.move);[e[t],e[i]]=[e[i],e[t]];const c=(0,n.$)(".ci-manage",k.questions),o=await(0,s.yJ)("/insights/questions/order",{ids:e});g={...g,...o},(0,l.UU)(c,"[data-manage]",e=>e.dataset.manage,()=>(0,n.XX)(k.questions,q(g,p))),(0,n.$)(`[data-manage="${a}"] [data-move="${r.dataset.move}"]`,k.questions)?.focus(),await F()}else if(e.target.closest("[data-edit]"))await x({question:i})&&await Promise.all([F(),S()]);else if(e.target.closest("[data-toggle-active]"))await(0,s.F6)(`/insights/questions/${a}`,{active:!i.active}),(0,o.oR)(i.active?`„${i.label}“ pausiert. Die bisherigen Antworten bleiben in der Auswertung.`:`„${i.label}“ ist wieder im Check-in.`,"success"),await Promise.all([F(),S()]);else if(e.target.closest("[data-delete]")){if(!await(0,o.ZD)({title:`„${i.label}“ löschen?`,text:"Die Frage und alle Antworten darauf werden gelöscht. Wenn du sie nur eine Weile nicht beantworten willst, pausiere sie stattdessen.",confirmLabel:"Löschen",danger:!0}))return;await(0,s.yH)(`/insights/questions/${a}`),(0,o.oR)("Frage gelöscht.","success"),await Promise.all([F(),S()])}}catch(e){(0,o.Kf)(e)}})}}}]);