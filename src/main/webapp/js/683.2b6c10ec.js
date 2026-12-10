"use strict";(self.webpackChunkfittrack_frontend=self.webpackChunkfittrack_frontend||[]).push([[683],{683(e,a,t){t.r(a),t.d(a,{generatorPage:()=>g});var n=t(198),i=t(566),l=t(767),s=t(69),r=t(655),d=t(113),o=t(906),c=t(51),m=t(873),h=t(757);const u={"5k":"Erste 5 km oder neue Bestzeit","10k":"Schneller und länger laufen",half:"21,1 km – der Klassiker",marathon:"42,2 km mit langem Aufbau",tri_sprint:"750 m Schwimmen, 20 km Rad, 5 km Laufen",tri_olympic:"1,5 km Schwimmen, 40 km Rad, 10 km Laufen",fitness:"Kraft, Ausdauer und Beweglichkeit",strength:"Muskelaufbau mit Progression",mix:"Deine eigene Kombination, z. B. Kraft, Laufen und Rad"},v=[["strength","Krafttraining","dumbbell"],["run","Laufen","footprints"],["bike","Radfahren","activity"],["swim","Schwimmen","waves"],["walk","Gehen & Wandern","footprints"],["mobility","Mobilität","heart"]],p={beginner:"Du trainierst bisher selten oder unregelmäßig.",intermediate:"Du trainierst seit einigen Monaten 2–4× pro Woche.",advanced:"Du trainierst regelmäßig und strukturiert, auch mit Intervallen."};async function g(){const[e,a]=await Promise.all([(0,l.qt)(),(0,l.zP)()]),g=(0,m.dR)(),f=(0,r.D5)("training",n.qy`
    ${(0,r.Vr)({eyebrow:n.qy`<a href="#/training" class="muted">← Training</a>`,title:"Trainingsplan generieren",lead:"Wähle dein Ziel und deinen Rahmen. Daraus entsteht ein Plan mit Phasen und Entlastungswochen, danach prüft der Server ihn auf Sicherheit."})}
    <div style="margin-bottom:16px">${(0,d.X$)(a)}</div>
    <div data-content></div>`),b=(0,n.$)("[data-content]",f);let $=null;const k=t.e(490).then(()=>t(490));return function l(r={},f=null){const w=r.goal??"half",y=r.environment??"both",D=r.days??e.defaultDays[4];(0,n.XX)(b,n.qy`
      <form id="gen-form" class="stack" style="gap:20px" novalidate>
        <section class="card">
          <div class="card-header"><div><h2>1. Dein Ziel</h2><div class="sub">Wofür möchtest du trainieren?</div></div></div>
          <div class="goal-grid" role="radiogroup" aria-label="Ziel">
            ${Object.entries(e.goals).map(([e,a])=>n.qy`
              <label class="goal-card"><input type="radio" name="goal" value="${e}" ${e===w?"checked":""}>
                ${(0,c.Kk)(c.Zv[e])}<span class="title">${a.label}</span><span class="desc">${u[e]}</span></label>`)}
          </div>
          <div class="mix-fields" data-mix-fields ${"mix"===w?"":"hidden"}>
            <div class="field mt-16"><span class="label" id="mix-label">Welche Sportarten?</span>
              <div class="mix-sports" role="group" aria-labelledby="mix-label">${v.map(([e,a,t])=>n.qy`
                <label class="mix-chip"><input type="checkbox" name="sports" value="${e}" ${(r.sports??["strength","run"]).includes(e)?"checked":""}>
                  ${(0,c.Kk)(t,"icon icon-sm")}<span>${a}</span></label>`)}</div>
              <span class="hint" data-mix-hint></span></div>
            <div class="form-row mt-12">
              <div class="field"><label for="g-other">Andere Sportart <span class="muted">(optional)</span></label>
                <input class="input" id="g-other" name="other" maxlength="40" value="${r.other??""}" placeholder="z. B. Klettern, Tennis, Tanzen"></div>
              <div class="field"><label for="g-wish">Wunsch an den Plan <span class="muted">(optional)</span></label>
                <input class="input" id="g-wish" name="wish" maxlength="300" value="${r.wish??""}" placeholder="z. B. mehr Ausdauer fürs Fußballspielen"></div>
            </div>
          </div>
        </section>
        <section class="card">
          <div class="card-header"><div><h2>2. Dein Rahmen</h2><div class="sub">Damit der Plan zu deinem Alltag passt.</div></div></div>
          <div class="form">
            <div class="field">
              <span class="label" id="lvl-label">Niveau</span>
              <div class="segmented" role="radiogroup" aria-labelledby="lvl-label">
                ${Object.entries(e.levels).map(([e,a])=>n.qy`<label><input type="radio" name="level" value="${e}" ${e===(r.level??"beginner")?"checked":""}>${a}</label>`)}
              </div>
              <span class="hint" data-level-hint></span>
            </div>
            <div class="form-row form-row-3">
              <div class="field"><label for="g-start">Start</label>
                <input class="input" id="g-start" type="date" name="startDate" value="${r.startDate??e.nextMonday}" min="${(0,m.fi)(g,-7)}" required>
                <span class="hint">Pläne beginnen immer an einem Montag.</span></div>
              <div class="field" data-event-field><label for="g-event">Wettkampftag (optional)</label>
                <input class="input" id="g-event" type="date" name="eventDate" value="${r.eventDate??""}" min="${g}">
                <span class="hint" data-event-hint>Mit Datum endet der Plan genau am Wettkampftag.</span></div>
              <div class="field" data-weeks-field><label for="g-weeks">Dauer</label>
                <select class="select" id="g-weeks" name="weeks">${Array.from({length:21},(e,a)=>a+4).map(e=>n.qy`<option value="${e}">${e} Wochen</option>`)}</select></div>
            </div>
            <div class="field">
              <span class="label" id="days-label">Trainingstage</span>
              <div class="weekday-toggle" role="group" aria-labelledby="days-label">
                ${h.w4.map((e,a)=>n.qy`<label title="${h.Z[a]}"><input type="checkbox" name="days" value="${a}" ${D.includes(a)?"checked":""}><span>${e}</span></label>`)}
              </div>
              <span class="hint" data-days-hint></span>
              <div data-cal-hint></div>
            </div>
          </div>
        </section>
        <section class="card">
          <div class="card-header"><div><h2>3. Wo trainierst du?</h2><div class="sub">Für draußen prüft FitTrack das Wetter an deinem Ort.</div></div></div>
          <div class="form">
            <div class="field">
              <div class="segmented" role="radiogroup" aria-label="Trainingsort">
                ${Object.entries(h.ox).map(([e,a])=>n.qy`<label><input type="radio" name="environment" value="${e}" ${e===y?"checked":""}>${(0,c.Kk)("indoor"===e?"home":"outdoor"===e?"sun":"cloud-sun","icon icon-sm")} ${a}</label>`)}
              </div>
              <span class="hint" data-place-hint></span>
            </div>
            <div data-location-wrap>
              <div data-location>${(0,d.CI)("Lädt …",{size:"sm"})}</div>
              <p class="small muted mt-8" data-horizon></p>
            </div>
          </div>
        </section>
        <div data-error></div>
        <div class="row" style="justify-content:flex-end">
          <a class="btn" href="#/training">Abbrechen</a>
          <button class="btn btn-primary" type="submit">Plan generieren</button>
        </div>
      </form>`);const x=(0,n.$)("#gen-form",b);f&&((0,o.KW)((0,n.$)("[data-error]",x),f),f.details&&(0,n.$)("[data-error]",x).insertAdjacentHTML("beforeend",`<div class="card mt-12">${(0,d.sV)(f.details)}</div>`));const W=()=>{const a=(0,n.Rc)(x),t=e.goals[a.goal],i=["run","tri"].includes(t.family);(0,n.$)("[data-event-field]",x).hidden=!i;const l=i&&(0,m.qT)(a.eventDate);(0,n.$)("[data-weeks-field]",x).hidden=l,l||x.dataset.weeksTouched||((0,n.$)("#g-weeks",x).value=String(t.defaultWeeks)),(0,n.$)("[data-level-hint]",x).textContent=p[a.level]??"";const s="mix"===t.family;if((0,n.$)("[data-mix-fields]",x).hidden=!s,s){const e=[].concat(a.sports??[]).map(e=>v.find(a=>a[0]===e)?.[1]).filter(Boolean);a.other?.trim()&&e.push(a.other.trim()),(0,n.$)("[data-mix-hint]",x).textContent=e.length?`Die Trainingstage werden reihum verteilt: ${e.join(", ")}.`:"Wähle mindestens eine Sportart oder trag eine eigene ein."}if(l&&(0,m.qT)(a.startDate)){const e=(0,m.$k)(a.startDate),t=0===e?a.startDate:(0,m.fi)(a.startDate,7-e),i=Math.floor((0,m.z$)(t,a.eventDate)/7)+1;(0,n.$)("[data-event-hint]",x).textContent=i>=4&&i<=30?`Ergibt ${i} Wochen Vorbereitung.`:"Zwischen Start und Wettkampf müssen 4 bis 30 Wochen liegen."}else(0,n.$)("[data-event-hint]",x).textContent="Mit Datum endet der Plan genau am Wettkampftag.";const r=[].concat(a.days??[]).map(Number).sort((e,a)=>e-a);(0,n.$)("[data-days-hint]",x).textContent=r.length<3||r.length>6?"Bitte 3 bis 6 Tage wählen (mindestens ein Ruhetag).":`${r.length} Tage pro Woche · lange Einheit am ${h.Z[r.at(-1)]}`,k.then(({PLACE_HINTS:e})=>{(0,n.$)("[data-place-hint]",x).textContent=e[a.environment]??""}),(0,n.$)("[data-location-wrap]",x).hidden="indoor"===a.environment};k.then(({HORIZON_TEXT:e,mountLocationField:a})=>{x.isConnected&&((0,n.$)("[data-horizon]",x).textContent=e,a((0,n.$)("[data-location]",x)))}).catch(()=>(0,n.XX)((0,n.$)("[data-location]",x),(0,d.h5)("warning","Die Ortsauswahl konnte nicht geladen werden."))),x.addEventListener("change",e=>{"weeks"===e.target.name&&(x.dataset.weeksTouched="1"),"goal"===e.target.name&&delete x.dataset.weeksTouched,W()}),x.addEventListener("input",W),r.weeks&&((0,n.$)("#g-weeks",x).value=String(r.weeks),x.dataset.weeksTouched="1"),W(),t.e(301).then(()=>t(301)).then(e=>e.renderGeneratorHint((0,n.$)("[data-cal-hint]",x),{selectedCount:()=>x.querySelectorAll("[name=days]:checked").length,onApply:e=>{x.querySelectorAll("[name=days]").forEach(a=>{a.checked=e.includes(Number(a.value))}),W()}})).catch(()=>{}),x.addEventListener("submit",async t=>{t.preventDefault();const r=(0,n.Rc)(x),c=e.goals[r.goal],h=[].concat(r.days??[]).map(Number),u=["run","tri"].includes(c.family)&&(0,m.qT)(r.eventDate),v={goal:r.goal,level:r.level,startDate:r.startDate,eventDate:u?r.eventDate:void 0,weeks:u?void 0:Number(r.weeks),days:h,environment:r.environment};if("mix"===c.family&&(v.sports=[].concat(r.sports??[]),v.other=r.other?.trim()||void 0,v.wish=r.wish?.trim()||void 0,!v.sports.length&&!v.other))return void(0,o.KW)((0,n.$)("[data-error]",x),new Error("Wähle mindestens eine Sportart für deinen individuellen Plan."));if(h.length<3||h.length>6)return void(0,o.KW)((0,n.$)("[data-error]",x),new Error("Bitte wähle 3 bis 6 Trainingstage."));const p="claude"===a.mode;(0,n.XX)(b,(0,d.UT)("Dein Plan wird erstellt …",p?"Die KI plant die Wochen, danach prüft der Server Umfang, Intensität und Ruhetage. Das kann 1–3 Minuten dauern.":"Der Vorlagen-Generator stellt deinen Plan zusammen …",{sport:"tri"===c.family?"swim":"run"===c.family?"run":void 0}));const g=Date.now(),f=setInterval(()=>(0,d.DW)(b,{},g),1e3);$=new AbortController,b.querySelector("[data-cancel]").addEventListener("click",()=>$?.abort());try{const e=await(0,i.dl)("/training/plans/generate",v,e=>{"progress"===e.type&&(0,d.DW)(b,e,g)},{signal:$.signal}),a=e?.plan;if(!a)throw new Error("Keine Antwort vom Server erhalten.");a.fallbackReason?(0,o.oR)(`Hinweis: ${a.fallbackReason} Der Plan stammt vom Vorlagen-Generator.`,"info"):(0,o.oR)("Plan erstellt und geprüft.","success"),(0,s.oo)(`/training/plan/${a.id}`)}catch(e){l(v,"AbortError"===e.name?null:e),"AbortError"===e.name&&(0,o.oR)("Generierung abgebrochen.")}finally{clearInterval(f),$=null}})}(),()=>$?.abort()}}}]);