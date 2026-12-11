"use strict";

const shots = {
  dashboard: ["dashboard-light.jpg", "The day ahead", "Filter the schedule by date and location to see what’s covered and where a manager needs to act.", "Coverage totals reflect the selected date and location."],
  directory: ["employees.jpg", "Staffing records", "The selected employee’s qualifications and availability are visible beside the roster.", "Role, skill, and certification records are distinct qualification types."],
  review: ["candidate-review.jpg", "Candidate review", "The manager sees eligible candidates and approval requirements before deciding whether to send offers.", "Opening the review does not send an offer."],
  offers: ["recovery-pending-dark.jpg", "Simultaneous offers", "The manager can track pending responses and see when the response window ends.", "The deadline is persisted when the broadcast is sent."],
  response: ["employee-offer-dark.jpg", "Employee response", "The employee can see the shift, its deadline, and their response controls.", "An employee session can respond only to its own offers."],
  covered: ["recovery-covered.jpg", "Confirmed coverage", "The recovery records Avery’s assignment after the first valid acceptance.", "The acceptance transaction also withdraws Jordan’s competing pending offer."],
  setup: ["setup-light.png", "First-run Dashboard in both themes", "Compare genuine captures taken during separate empty-workspace checks.", "The Dashboard guides the first manager through setup before shifts have been recorded."]
};

const themeButton = document.querySelector("#appearance");
const heroShot = document.querySelector("#hero-shot");
const heroCaption = document.querySelector("#hero-caption");
const preference = matchMedia("(prefers-color-scheme: light)");
let override = null;
try { override = localStorage.getItem("shiftrepair-showcase-theme"); } catch {}
function applyTheme() {
  const light = override === "light" || (override !== "dark" && preference.matches);
  document.documentElement.dataset.theme = light ? "light" : "dark";
  themeButton.setAttribute("aria-pressed", String(light));
  heroShot.src = light ? "assets/dashboard-light.jpg" : "assets/recovery-pending-dark.jpg";
  heroShot.width = light ? 1842 : 1884;
  heroShot.height = light ? 1094 : 1086;
  heroShot.alt = light ? "Light mode Dashboard showing a completed recovery and the daily schedule" : "Dark mode Recovery Detail with candidate results and pending offers";
  heroCaption.textContent = light ? "Dashboard · Completed recovery" : "Recovery Detail · Offers pending";
}
applyTheme();
preference.addEventListener("change", applyTheme);
themeButton.addEventListener("click", () => {
  override = document.documentElement.dataset.theme === "light" ? "dark" : "light";
  try { localStorage.setItem("shiftrepair-showcase-theme", override); } catch {}
  applyTheme();
});

const tabs = [...document.querySelectorAll("[role=tab]")];
const image = document.querySelector("#gallery-image");
const comparison = document.querySelector("#compare");
const title = document.querySelector("#shot-title");
const hint = document.querySelector(".hint");
const noteButton = document.querySelector("#shot-help");
const zoom = document.querySelector("#zoom-shot");
let activeShot = "offers";

const featureNotes = {
  eligibility: "Active status, qualifications, availability, conflicts, and hour checks determine who can receive an offer.",
  scoring: "Workload, fairness, and response history help rank candidates. Availability is checked separately.",
  offers: "The manager confirms the broadcast. Eligible recipients receive in-app offers at the same time.",
  deadline: "Recipients in the same broadcast share a saved deadline based on the time remaining before the shift.",
  acceptance: "The first valid acceptance records the assignment and withdraws competing pending offers in one transaction."
};
const featureButtons = [...document.querySelectorAll("[data-feature]")];
const featureNote = document.querySelector("#feature-note");
let selectedFeature = featureButtons[0];
function describeFeature(button) {
  featureNote.textContent = featureNotes[button.dataset.feature];
}
featureButtons.forEach(button => {
  button.addEventListener("pointerenter", event => {
    if (event.pointerType === "mouse") describeFeature(button);
  });
  button.addEventListener("pointerleave", () => {
    describeFeature(featureButtons.find(item => item === document.activeElement) || selectedFeature);
  });
  button.addEventListener("focus", () => describeFeature(button));
  button.addEventListener("blur", () => describeFeature(selectedFeature));
  button.addEventListener("click", () => {
    selectedFeature = button;
    featureButtons.forEach(item => item.setAttribute("aria-pressed", String(item === button)));
    describeFeature(button);
  });
});

function showShot() {
  const [file, heading, caption, note] = shots[activeShot];
  const theme = document.querySelector("[name=capture]:checked").value;
  image.src = "assets/" + (activeShot === "setup" ? "setup-" + theme + ".png" : file);
  image.alt = activeShot === "setup" ? heading + ": " + theme + " theme" : heading;
  title.textContent = heading;
  document.querySelector("#shot-caption").textContent = caption;
  document.querySelector("#shot-tip").textContent = note;
  zoom.setAttribute("aria-label", "Enlarge " + image.alt);
  comparison.hidden = activeShot !== "setup";
  closeNote();
}
function selectTab(tab) {
  tabs.forEach(item => {
    item.setAttribute("aria-selected", String(item === tab));
    item.tabIndex = item === tab ? 0 : -1;
  });
  document.querySelector("#gallery-panel").setAttribute("aria-labelledby", tab.id);
  activeShot = tab.dataset.shot;
  showShot();
}
tabs.forEach((tab, index) => {
  tab.addEventListener("click", () => selectTab(tab));
  tab.addEventListener("keydown", event => {
    const offsets = {ArrowLeft: -1, ArrowRight: 1};
    let next;
    if (event.key in offsets) next = (index + offsets[event.key] + tabs.length) % tabs.length;
    else if (event.key === "Home") next = 0;
    else if (event.key === "End") next = tabs.length - 1;
    else return;
    event.preventDefault();
    selectTab(tabs[next]);
    tabs[next].focus();
  });
});
comparison.addEventListener("change", showShot);

function closeNote() {
  hint.dataset.open = "false";
  noteButton.setAttribute("aria-expanded", "false");
}
hint.addEventListener("pointerleave", () => delete hint.dataset.dismissed);
noteButton.addEventListener("blur", () => delete hint.dataset.dismissed);
noteButton.addEventListener("click", () => {
  const open = hint.dataset.open !== "true";
  hint.dataset.dismissed = String(!open);
  hint.dataset.open = String(open);
  noteButton.setAttribute("aria-expanded", String(open));
});
document.addEventListener("pointerdown", event => {
  if (!hint.contains(event.target)) closeNote();
});
noteButton.addEventListener("keydown", event => {
  if (event.key === "Escape") {
    closeNote();
    hint.dataset.dismissed = "true";
  }
});

const viewer = document.querySelector("#viewer");
const viewerImage = document.querySelector("#viewer-image");
const magnify = document.querySelector("#magnify");
let opener;
function setMagnification(enabled) {
  viewerImage.dataset.magnified = String(enabled);
  magnify.setAttribute("aria-pressed", String(enabled));
  magnify.textContent = enabled ? "Fit image" : "Zoom in";
}
magnify.addEventListener("click", () => setMagnification(magnify.getAttribute("aria-pressed") !== "true"));
function enlarge(src, label, control) {
  opener = control;
  viewerImage.src = src;
  viewerImage.alt = label;
  document.querySelector("#viewer-title").textContent = label;
  setMagnification(false);
  viewer.showModal();
}
zoom.addEventListener("click", () => enlarge(image.src, image.alt, zoom));
const heroZoom = document.querySelector("#zoom-hero");
heroZoom.addEventListener("click", () => enlarge(heroShot.src, heroShot.alt, heroZoom));
document.querySelectorAll("[data-diagram]").forEach(control => {
  control.addEventListener("click", () => enlarge("assets/" + control.dataset.diagram, control.querySelector("img").alt, control));
});
viewer.addEventListener("click", event => {
  if (event.target === viewer) {
    const rect = viewer.getBoundingClientRect();
    if (event.clientX < rect.left || event.clientX > rect.right || event.clientY < rect.top || event.clientY > rect.bottom) viewer.close();
  }
});
viewer.addEventListener("close", () => opener.focus());

const factors = {workload: 45, fairness: 35, response: 20};
const inputs = Object.keys(factors).map(id => document.getElementById(id));
function updateScore() {
  let total = 0;
  inputs.forEach(input => {
    document.getElementById(input.id + "-value").textContent = input.value;
    total += Number(input.value) * factors[input.id];
  });
  document.querySelector("#score-total").value = (total / 100).toFixed(1) + " / 100";
}
inputs.forEach(input => input.addEventListener("input", updateScore));
updateScore();
