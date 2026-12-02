"use strict";(self.webpackChunkfittrack_frontend=self.webpackChunkfittrack_frontend||[]).push([[852],{852(e,t,a){a.d(t,{renderFridge:()=>g});var s=a(198),i=a(566),n=a(519),r=a(51),l=a(113),d=a(906),c=a(873),o=a(757);const u=[["kcal","Kalorien","kcal"],["protein","Eiweiß","g"],["carbs","Kohlenhydrate","g"],["fat","Fett","g"]],p={fridge:"vorhanden",pantry:"Vorrat",missing:"fehlt"},m={kcal:"Kalorien",protein:"Eiweiß",carbs:"Kohlenh.",fat:"Fett"};async function g(e,{meta:t,onApplied:a}){const g=(0,c.dR)(),[f,h]=await Promise.all([(0,i.Jt)("/nutrition/fridge"),(0,i.Jt)(`/nutrition/day${(0,i.P)({date:g})}`)]),$=f.foods,b=Object.fromEntries($.map(e=>[e.id,e])),y=new Set(f.saved.items);let v=f.saved.diet,k=new Set(f.saved.exclude),w=function(e=new Date){const t=60*e.getHours()+e.getMinutes();return t<630?"breakfast":t<870?"lunch":t<1050?"snack":"dinner"}(),q="",z=null;const K=Object.fromEntries(u.map(([e])=>[e,Math.max(0,h.targets[e]-h.totals[e])])),Z=[...new Set($.map(e=>e.category))];(0,s.XX)(e,s.qy`<div data-fridge-root></div>`);const x=(0,s.$)("[data-fridge-root]",e),X=(0,s.sg)(()=>{(0,i.yJ)("/nutrition/fridge",{fridge:[...y],diet:v,exclude:[...k]}).catch(()=>{})},800),E=()=>{const e=q.trim().toLowerCase();return Z.map(t=>{const a=$.filter(a=>a.category===t&&(t=>!e||t.name.toLowerCase().includes(e)||t.category.toLowerCase().includes(e))(a));return a.length?s.qy`<div class="fridge-cat"><div class="tiny muted strong">${t}</div><div class="fridge-chips">
        ${a.map(e=>s.qy`<button type="button" class="fridge-chip" data-fridge-toggle="${e.id}" aria-pressed="${String(y.has(e.id))}">${e.name}${e.pantry?s.qy` <span class="tiny muted">Vorrat</span>`:""}</button>`)}</div></div>`:""})},S=()=>y.size?s.qy`<div class="fridge-chips">${[...y].map(e=>s.qy`<button type="button" class="fridge-chip is-selected" data-fridge-toggle="${e}" aria-pressed="true" aria-label="${b[e].name} entfernen">${b[e].name} ${(0,r.Kk)("x","icon icon-sm")}</button>`)}</div>`:s.qy`<p class="small muted">Noch leer. Tippe unten an, was du gerade dahast.</p>`;function R(){var e,a,i;(0,s.XX)(x,s.qy`
      <div class="grid grid-3" style="align-items:start">
        <section class="card span-2">
          <div class="card-header"><div><h2>Was hast du da?</h2><div class="sub">${y.size} ${1===y.size?"Zutat":"Zutaten"} im Kühlschrank · wird für dich gespeichert</div></div>
            ${y.size?s.qy`<button type="button" class="btn btn-ghost btn-sm" data-fridge-clear>Leeren</button>`:(0,r.Kk)("fridge")}</div>
          <div data-fridge-selected>${S()}</div>
          <div class="search-wrap mt-12">${(0,r.Kk)("search")}<input class="input input-search" type="search" data-fridge-filter placeholder="Zutat suchen, z. B. Eier, Reis, Paprika" value="${q}" aria-label="Zutat suchen" autocomplete="off"></div>
          <div class="fridge-picker" data-fridge-picker>${E()}</div>
          <p class="tiny muted mt-8">Salz, Pfeffer, Gewürze und Essig setzt FitTrack voraus; Öl, Brühe und Sojasoße gelten als Vorrat.</p>
        </section>
        <section class="card">
          <div class="card-header"><div><h3>Heute noch offen</h3><div class="sub">Tagesziel minus Gegessenes</div></div></div>
          ${a=K,i=z?.target,s.qy`<table class="table fridge-targets"><thead><tr><th></th><th class="num">Heute offen</th><th class="num">Diese Mahlzeit</th></tr></thead>
    <tbody>${u.map(([e,t,r])=>s.qy`<tr><td>${t}</td><td class="num">${(0,n.bu)(a[e])} ${r}</td><td class="num">${i?`${(0,n.bu)(i[e])} ${r}`:"–"}</td></tr>`)}</tbody></table>`}
          <form class="form mt-12" id="fridge-form">
            <div class="field"><span class="label" id="fr-meal">Für welche Mahlzeit?</span>
              <div class="segmented segmented-wrap" role="radiogroup" aria-labelledby="fr-meal">${Object.entries(o.Zv).map(([e,t])=>s.qy`<label><input type="radio" name="meal" value="${e}" ${e===w?"checked":""}>${t}</label>`)}</div></div>
            <div class="field"><span class="label" id="fr-diet">Ernährungsform</span>
              <div class="segmented" role="radiogroup" aria-labelledby="fr-diet">${Object.entries(t.diets).map(([e,t])=>s.qy`<label><input type="radio" name="diet" value="${e}" ${e===v?"checked":""}>${t}</label>`)}</div></div>
            <details class="small"><summary class="muted" style="cursor:pointer">Ausschließen${k.size?` (${k.size})`:""}</summary>
              <div class="row wrap mt-8" style="gap:12px">${Object.entries(t.allergens).map(([e,t])=>s.qy`<label class="checkbox"><input type="checkbox" name="exclude" value="${e}" ${k.has(e)?"checked":""}><span>${t}</span></label>`)}</div></details>
            <div data-error></div>
            <button type="submit" class="btn btn-primary" ${y.size?"":"disabled"}>Rezepte vorschlagen</button>
          </form>
        </section>
      </div>
      <div class="mt-16" data-fridge-results>${z?(e=z,s.qy`
    ${e.notice?s.qy`<div class="notice notice-warning mb-12">${(0,l.h5)("warning","Ohne KI erstellt")}<p class="small muted">${e.notice}</p></div>`:""}
    ${e.light?s.qy`<div class="notice mb-12">${(0,l.h5)("good","Kalorienziel für heute fast erreicht")}<p class="small muted">Deshalb nur leichte, eiweißreiche Ideen um ${(0,n.bu)(e.target.kcal)} kcal.</p></div>`:""}
    <div class="row-between wrap" style="margin-bottom:12px">
      <h2>Vorschläge für ${o.Zv[e.meal]}</h2>
      <span class="small muted">${"ai"===e.source?"Von der KI erfunden, Nährwerte vom Server nachgerechnet":"Aus der Rezeptdatenbank, Portionen auf dein Ziel skaliert"}</span>
    </div>
    ${e.recipes.length?s.qy`<div class="grid grid-3" style="align-items:start">${e.recipes.map((t,a)=>function(e,t,a){return s.qy`<section class="card fridge-recipe">
    <div class="row-between wrap" style="gap:8px">${i=e,l=a.source,"ai"===i.recipeId?s.qy`<span class="badge">KI</span>`:"leftovers"===i.recipeId?s.qy`<span class="badge">${(0,r.Kk)("fridge","icon icon-sm")}Resteküche</span>`:s.qy`<span class="badge">${(0,r.Kk)("layers","icon icon-sm")}${"ai"===l?"Rezept":"Rezeptdatenbank"}</span>`}
      ${e.minutes?s.qy`<span class="badge">${(0,r.Kk)("clock","icon icon-sm")}${e.minutes} min</span>`:""}</div>
    <h3>${e.title}</h3>
    ${e.why?s.qy`<p class="small muted">${e.why}</p>`:""}
    ${function(e){return s.qy`<div class="fridge-fit" title="Prozent: Anteil am Ziel dieser Mahlzeit">${u.map(([t,,a])=>{const i=e.fit[t],r=null==i?"":"protein"===t?i>=85?"good":"warning":i>120?"warning":"good";return s.qy`<div><span class="tiny muted">${m[t]}</span><span class="tabular strong">${(0,n.bu)(e.totals[t])} ${a}</span>
      <span class="tiny tabular ${r?`fit-${r}`:"muted"}">${null==i?"":`${i} %`}</span></div>`})}</div>`}(e)}
    <ul class="fridge-items">${e.items.map(e=>s.qy`<li class="is-${e.status}">
      <span class="fridge-mark" title="${p[e.status]}">${"fridge"===e.status?(0,r.Kk)("check","icon icon-sm"):"pantry"===e.status?(0,r.Kk)("archive","icon icon-sm"):(0,r.Kk)("plus","icon icon-sm")}</span>
      <span>${e.name}${"fridge"!==e.status?s.qy` <span class="tiny muted">(${p[e.status]})</span>`:""}</span>
      <span class="tabular muted">${(0,n.bu)(e.grams)} g · ${(0,n.bu)(e.kcal)} kcal</span></li>`)}</ul>
    ${e.missing.length?s.qy`<p class="tiny muted">${(0,r.Kk)("alert-triangle","icon icon-sm")} Einkaufen: ${e.missing.join(", ")}</p>`:""}
    ${e.steps?.length?s.qy`<details class="small"><summary style="cursor:pointer" class="muted">Zubereitung</summary>
      <ol class="fridge-steps">${e.steps.map(e=>s.qy`<li>${e}</li>`)}</ol></details>`:""}
    <div class="row-between wrap mt-8">
      <span class="tiny muted">E ${(0,n.bu)(e.totals.protein)} g · K ${(0,n.bu)(e.totals.carbs)} g · F ${(0,n.bu)(e.totals.fat)} g</span>
      <button type="button" class="btn btn-sm btn-primary" data-fridge-apply="${t}">${(0,r.Kk)("plus","icon icon-sm")} Ins Tagebuch</button>
    </div>
  </section>`;var i,l}(t,a,e))}</div>`:s.qy`<div class="card"><p class="small muted">Mit diesen Zutaten passt kein Rezept aus der Datenbank. Wähle mehr Zutaten (z. B. eine Eiweißquelle und eine Beilage) oder lass die KI ran, sobald ein Admin sie freigibt.</p></div>`}
    <p class="tiny muted mt-12">Prozent = Anteil am Ziel dieser Mahlzeit. Die Mahlzeit bekommt ihren Anteil an dem, was heute noch offen ist (${e.share} %, verteilt auf die Mahlzeiten ohne Eintrag: ${e.openMeals.map(e=>o.Zv[e]).join(", ")}).</p>`):""}</div>`)}x.oninput=e=>{e.target.matches("[data-fridge-filter]")&&(q=e.target.value,(0,s.XX)((0,s.$)("[data-fridge-picker]",x),E()))},x.onchange=e=>{const t=e.target;"meal"===t.name&&(w=t.value),"diet"===t.name&&(v=t.value,X()),"exclude"===t.name&&(k=new Set([...x.querySelectorAll("[name=exclude]:checked")].map(e=>e.value)),X())},x.onclick=async e=>{const t=e.target.closest("[data-fridge-toggle]");if(t){const e=t.dataset.fridgeToggle;return y.has(e)?y.delete(e):y.add(e),(0,s.XX)((0,s.$)("[data-fridge-selected]",x),S()),(0,s.XX)((0,s.$)("[data-fridge-picker]",x),E()),(0,s.$)(".card-header .sub",x).textContent=`${y.size} ${1===y.size?"Zutat":"Zutaten"} im Kühlschrank · wird für dich gespeichert`,(0,s.$)("#fridge-form [type=submit]",x).disabled=!y.size,void X()}if(e.target.closest("[data-fridge-clear]"))return y.clear(),R(),void X();const n=e.target.closest("[data-fridge-apply]");if(n&&z){const e=z.recipes[Number(n.dataset.fridgeApply)];await(0,d.S2)(n,async()=>{try{for(const t of e.items)await(0,i.bE)("/nutrition/log",{date:z.date,meal:z.meal,foodRef:t.ref,grams:t.grams});(0,d.oR)(`„${e.title}“ steht im Tagebuch (${o.Zv[z.meal]}).`,"success"),a?.()}catch(e){(0,d.Kf)(e)}})}},x.onsubmit=async e=>{e.preventDefault();const t=e.target,a=t.querySelector("[type=submit]"),n=(0,s.$)("[data-fridge-results]",x);(0,s.XX)(n,(0,l.CI)("Suche Rezepte, die zu deinem Tag passen …")),await(0,d.S2)(a,async()=>{try{z=await(0,i.bE)("/nutrition/fridge/suggest",{date:g,meal:w,fridge:[...y],diet:v,exclude:[...k]}),R(),(0,s.$)("[data-fridge-results]",x).scrollIntoView({behavior:"smooth",block:"start"})}catch(e){(0,s.XX)(n,""),(0,d.KW)((0,s.$)("[data-error]",t),e)}})},R()}}}]);