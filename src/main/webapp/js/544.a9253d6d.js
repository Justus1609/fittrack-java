"use strict";(self.webpackChunkfittrack_frontend=self.webpackChunkfittrack_frontend||[]).push([[544],{544(t,e,a){a.d(e,{openAvatarEditor:()=>m});var n=a(198),s=a(566),i=a(767),r=a(906),o=a(113),l=a(51),c=a(920),d=a(989);const u=480,h={avatar:"Dein gezeichneter Avatar – mit Objekten, die du dir verdienst.",photo:"Ein eigenes Foto. Nur du siehst es.",initials:"Die Anfangsbuchstaben deines Namens."};function m({user:t,rewards:e,onChange:a}){const m=(0,c.vF)(t.avatar);"initials"===m.mode&&(m.mode="avatar");const p=Object.fromEntries(e.items.map(t=>[t.id,t]));let b=null,g=!1;const{dialog:v,close:$,body:f}=(0,r.qf)({title:"Profilbild anpassen",subtitle:"Gestalte deinen Avatar, lade ein Foto hoch oder bleib bei deinen Initialen.",wide:!0,content:n.qy`
      <div class="avatar-editor">
        <div class="avatar-editor-side">
          <div data-preview></div>
          <div class="segmented" role="group" aria-label="Darstellung">
            ${Object.entries(c.hT).map(([t,e])=>n.qy`<button type="button" data-mode="${t}">${e}</button>`)}
          </div>
          <p class="tiny muted" data-mode-hint></p>
        </div>
        <div class="avatar-editor-main" data-panel></div>
      </div>`,actions:n.qy`<div class="grow" data-error></div>
      <button class="btn" type="button" data-close>Abbrechen</button>
      <button class="btn btn-primary" type="button" data-save>Speichern</button>`,onClose:()=>{g&&a?.()}}),w=(0,n.$)("[data-panel]",v),y=(0,n.$)("[data-error]",v),k=(t,e)=>(0,n.XX)(y,n.qy`<div class="form-hint" role="status">${(0,l.Kk)(t)}<span>${e}</span></div>`),q=t=>Object.entries(c.E0).filter(([,e])=>e===t).map(([t])=>p[t])[0],A=(t,e)=>n.qy`<div class="swatches">${Object.entries(e).map(([e,a])=>{const s="background"===t?q(e):void 0,i=s&&!s.unlocked;return n.qy`<button type="button" class="swatch ${i?"locked":""} ${s?"reward":""}" data-set="${t}" data-value="${e}"
            aria-pressed="${String(m[t]===e)}" ${i?n.qy`aria-disabled="true"`:""}
            aria-label="${a.label}${i?`, gesperrt: ${(0,d.Pg)(s)}, bisher ${s.progress} von ${s.threshold}`:""}"
            title="${a.label}${s?` – ${i?"gesperrt, ":""}${(0,d.Pg)(s)}`:""}" style="background:${a.color}">${i?(0,l.Kk)("lock","icon icon-sm"):""}</button>`})}</div>`,E=(t,e,{view:a,face:s=!1,without:i})=>{const r={...m.items};for(const t of i)r[t]=null;return n.qy`<div class="avatar-thumbs">${Object.entries(e).map(([e,i])=>n.qy`
      <button type="button" class="avatar-thumb" data-set="${t}" data-value="${e}" aria-pressed="${String(m[t]===e)}">
        <span class="avatar-thumb-img ${s?"face":""}">${(0,c.YY)({...m,[t]:e,items:r},{view:a})}</span>
        <span>${i.label}</span>
      </button>`)}</div>`};function D(t){const e=m.items[t.slot]===t.id,a=(0,c.YY)({...m,items:{...m.items,[t.slot]:t.id}},{view:"extra"===t.slot?c.gR.full:c.gR.head});if(t.unlocked)return n.qy`<button type="button" class="avatar-thumb" data-item="${t.id}" aria-pressed="${String(e)}">
        <span class="avatar-thumb-img">${a}</span><span>${t.label}</span>
        <span class="avatar-thumb-note">${e?n.qy`${(0,l.Kk)("check","icon icon-sm")} angelegt`:"freigeschaltet"}</span></button>`;const s="nutrition"===t.track;return n.qy`<button type="button" class="avatar-thumb locked" data-item="${t.id}" aria-disabled="true"
                        aria-label="${t.label}, gesperrt: ${(0,d.Pg)(t)}, bisher ${t.progress} von ${t.threshold}">
      <span class="avatar-thumb-img">${a}<span class="lock"><span>${(0,l.Kk)("lock","icon icon-sm")}</span></span></span>
      <span>${t.label}</span>
      <span class="avatar-thumb-note" title="${(0,d.Pg)(t)}">${(0,l.Kk)(s?"utensils":"dumbbell","icon icon-sm")} ${s?(0,d.D5)(t.threshold):(0,d.$f)(t.threshold)}</span>
      ${(0,o.K7)(t.progress/t.threshold*100,{thin:!0,neutral:!0,label:`${t.progress} von ${t.threshold}`})}
    </button>`}const F=()=>n.qy`
    <section class="avatar-group"><h3>Hautfarbe</h3>${A("skin",c.Cr)}</section>
    <section class="avatar-group"><h3>Frisur</h3>${E("hair",c.AN,{view:c.gR.head,without:["headwear"]})}</section>
    <section class="avatar-group"><h3>Haarfarbe</h3>${A("hairColor",c.g4)}</section>
    <section class="avatar-group"><h3>Augenpartie</h3>${E("eyes",c.Pu,{view:c.gR.face,face:!0,without:["headwear","eyewear"]})}</section>
    <section class="avatar-group"><h3>Hintergrund</h3>${A("background",c.YQ)}</section>
    ${function(){const t=e.streaks.nutrition,a=e.streaks.training;return n.qy`<section class="avatar-group">
      <h3>Objekte</h3>
      <p class="small muted">${e.allUnlocked?"Als Admin stehen dir alle Objekte und der Hintergrund Neon-Lime sofort zur Verfügung.":`Objekte und den Hintergrund Neon-Lime schaltest du mit Serien frei und behältst sie dann. Aktuell: ${(0,d.D5)(t.current)} Ernährungstagebuch und ${(0,d.$f)(a.current)} Training in Folge (eine Woche zählt ab ${a.daysPerWeek} Trainingstagen).`}</p>
      ${Object.entries(c.Gg).map(([t,a])=>n.qy`
        <h4>${a}</h4>
        <div class="avatar-thumbs">${e.items.filter(e=>e.slot===t).sort((t,e)=>Number(e.unlocked)-Number(t.unlocked)||e.progress/e.threshold-t.progress/t.threshold).map(D)}</div>`)}
    </section>`}()}`,P=()=>n.qy`
    <section class="avatar-group"><h3>Initialen</h3>
      <p class="small muted">FitTrack zeigt die Anfangsbuchstaben deines Namens. Die Farbe bestimmst du selbst.</p></section>
    <section class="avatar-group"><h3>Hintergrund</h3>${A("background",c.YQ)}</section>`,x=()=>n.qy`
    <section class="avatar-group"><h3>Eigenes Foto</h3>
      <p class="small muted">Wähle ein Bild von deinem Gerät und lege den Ausschnitt fest. Gespeichert wird nur der verkleinerte Ausschnitt, verschlüsselt wie deine übrigen Daten.</p>
      ${b?n.qy`
        <div class="cropper mt-16">
          <canvas width="${u}" height="${u}" data-crop tabindex="0" role="img"
                  aria-label="Bildausschnitt. Mit der Maus ziehen oder mit den Pfeiltasten verschieben."></canvas>
          <label class="cropper-zoom small"><span>Zoom</span><input type="range" min="1" max="4" step="0.01" value="1" data-zoom></label>
          <div class="row wrap" style="justify-content:center">
            <button type="button" class="btn" data-crop-cancel>Verwerfen</button>
            <button type="button" class="btn btn-primary" data-crop-save>${(0,l.Kk)("check","icon icon-sm")} Foto übernehmen</button>
          </div>
        </div>`:n.qy`
        <div class="row wrap mt-16">
          <label class="btn file-btn ${m.photo?"":"btn-primary"}">${(0,l.Kk)("upload","icon icon-sm")} ${m.photo?"Anderes Foto wählen":"Foto auswählen"}
            <input type="file" accept="image/*" class="visually-hidden" data-file></label>
          ${m.photo?n.qy`<button type="button" class="btn btn-danger" data-photo-delete>${(0,l.Kk)("trash","icon icon-sm")} Foto löschen</button>`:""}
        </div>`}
    </section>`;function K(){(0,n.XX)((0,n.$)("[data-preview]",v),(0,c.hi)({...t,avatar:m},{size:"xl",label:"Vorschau deines Profilbilds"}));for(const t of v.querySelectorAll("[data-mode]"))t.setAttribute("aria-pressed",String(t.dataset.mode===m.mode));(0,n.$)("[data-mode-hint]",v).textContent=h[m.mode],(0,r.KW)(y,null),"photo"===m.mode&&b||(0,n.XX)(w,{avatar:F,photo:x,initials:P}[m.mode]())}async function L(t){try{const e=await async function(t){if(t.size>26214400)throw new Error("Das Bild ist größer als 25 MB. Bitte wähle ein kleineres.");let e;try{e=await createImageBitmap(t,{imageOrientation:"from-image"})}catch{try{const a=await new Promise((e,a)=>{const n=new FileReader;n.onload=()=>e(n.result),n.onerror=()=>a(n.error),n.readAsDataURL(t)});e=new Image,e.src=a,await e.decode()}catch{throw new Error("Dieses Bild kann dein Browser nicht lesen. Bitte nimm ein JPEG oder PNG.")}}const a=e.naturalWidth||e.width,n=e.naturalHeight||e.height;if(Math.min(a,n)<64)throw new Error("Das Bild ist zu klein (mindestens 64 × 64 Pixel).");const s=Math.min(1,1600/Math.max(a,n)),i=document.createElement("canvas");return i.width=Math.round(a*s),i.height=Math.round(n*s),i.getContext("2d").drawImage(e,0,0,i.width,i.height),e.close?.(),i}(t);b={},(0,n.XX)(w,x()),b=function(t,e){const a=t.getContext("2d"),n=u/Math.min(e.width,e.height);let s=1,i=e.width/2,r=e.height/2;const o=(t,a)=>{const o=n*s*(a/u);t.fillStyle="#ffffff",t.fillRect(0,0,a,a),t.imageSmoothingQuality="high",t.drawImage(e,a/2-i*o,a/2-r*o,e.width*o,e.height*o)},l=()=>{(()=>{const t=u/(2*n*s);i=Math.min(Math.max(i,t),e.width-t),r=Math.min(Math.max(r,t),e.height-t)})(),o(a,u)},c=(e,a)=>{const o=u/t.getBoundingClientRect().width/(n*s);i-=e*o,r-=a*o,l()};let d=null;t.addEventListener("pointerdown",e=>{d={x:e.clientX,y:e.clientY},t.setPointerCapture(e.pointerId)}),t.addEventListener("pointermove",t=>{d&&(c(t.clientX-d.x,t.clientY-d.y),d={x:t.clientX,y:t.clientY})});const h=()=>{d=null};return t.addEventListener("pointerup",h),t.addEventListener("pointercancel",h),t.addEventListener("keydown",t=>{const e={ArrowLeft:[12,0],ArrowRight:[-12,0],ArrowUp:[0,12],ArrowDown:[0,-12]}[t.key];e&&(t.preventDefault(),c(e[0],e[1]))}),l(),{setZoom(t){s=Math.min(4,Math.max(1,t)),l()},toDataUrl(){const t=document.createElement("canvas");return t.width=320,t.height=320,o(t.getContext("2d"),320),t.toDataURL("image/jpeg",.86)}}}((0,n.$)("[data-crop]",w),e),(0,r.KW)(y,null)}catch(t){b=null,(0,r.KW)(y,t)}}return v.addEventListener("click",async t=>{const e=t.target.closest("[data-mode]");if(e)return m.mode=e.dataset.mode,b=null,void K();const a=t.target.closest("[data-set]");if(a){const t="background"===a.dataset.set?q(a.dataset.value):void 0;return t&&!t.unlocked?void k("lock",`„${t.label}“ gibt es für ${(0,d.Pg)(t)}. Bisher: ${t.progress} von ${t.threshold}.`):(m[a.dataset.set]=a.dataset.value,void K())}const n=t.target.closest("[data-item]");if(n){const t=p[n.dataset.item];return t.unlocked?(m.items[t.slot]=m.items[t.slot]===t.id?null:t.id,void K()):void k("lock",`„${t.label}“ gibt es für ${(0,d.Pg)(t)}. Bisher: ${t.progress} von ${t.threshold}.`)}if(t.target.closest("[data-crop-cancel]"))return b=null,void K();const o=t.target.closest("[data-crop-save]");if(o)return void await(0,r.S2)(o,async()=>{try{const t=await(0,s.yJ)("/avatar/photo",{image:b.toDataUrl()});i.wk.user=t.user,m.photo=t.user.avatar.photo,m.mode="photo",b=null,g=!0,K(),k("check-circle","Foto gespeichert.")}catch(t){(0,r.KW)(y,t)}});if(t.target.closest("[data-photo-delete]")){if(!await(0,r.ZD)({title:"Foto löschen?",text:"Das Foto wird vom Server entfernt. Dein Profilbild zeigt danach wieder deinen Avatar oder deine Initialen.",confirmLabel:"Löschen",danger:!0}))return;try{const t=await(0,s.yH)("/avatar/photo");i.wk.user=t.user,m.photo=null,m.mode="avatar",g=!0,K(),k("check-circle","Foto gelöscht.")}catch(t){(0,r.KW)(y,t)}return}const l=t.target.closest("[data-save]");if(l){if("photo"===m.mode&&!m.photo)return void(0,r.KW)(y,new Error(b?"Übernimm zuerst das Foto.":"Wähle zuerst ein Foto aus."));await(0,r.S2)(l,async()=>{try{const{mode:t,skin:e,hair:a,hairColor:n,eyes:o,background:l,items:c}=m,d=await(0,s.yJ)("/avatar",{mode:t,skin:e,hair:a,hairColor:n,eyes:o,background:l,items:c});i.wk.user=d.user,g=!0,(0,r.oR)("Profilbild gespeichert.","success"),$()}catch(t){(0,r.KW)(y,t)}})}}),v.addEventListener("change",t=>{const e=t.target.closest("[data-file]");e?.files?.[0]&&L(e.files[0])}),v.addEventListener("input",t=>{t.target.matches("[data-zoom]")&&b?.setZoom?.(Number(t.target.value))}),K(),{dialog:v,close:$,body:f}}}}]);