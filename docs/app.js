const root = document.documentElement;
const sections = [...document.querySelectorAll("section")];
const links = [...document.querySelectorAll(".side a")];
const search = document.querySelector(".search input");
const empty = document.querySelector(".empty");

document.querySelector(".theme").addEventListener("click", () => {
  root.dataset.theme = root.dataset.theme === "dark" ? "light" : "dark";
  localStorage.setItem("theme", root.dataset.theme);
});

const menu = document.querySelector(".menu");
const setMenu = (open) => {
  document.body.classList.toggle("open", open);
  menu.setAttribute("aria-expanded", open);
};
menu.addEventListener("click", () => setMenu(!document.body.classList.contains("open")));
document.querySelector(".scrim").addEventListener("click", () => setMenu(false));
links.forEach((a) => a.addEventListener("click", () => setMenu(false)));

// highlights the section being read; a clicked link stays on until the reader scrolls, since the last sections never reach the top
const setOn = (id) => links.forEach((a) => a.classList.toggle("on", a.hash === "#" + id));
let pinned = false;
let queued = false;
const spy = () => {
  queued = false;
  if (pinned) return;
  const atEnd = innerHeight + scrollY >= document.documentElement.scrollHeight - 2;
  const line = atEnd ? innerHeight : innerHeight * 0.3;
  let current;
  for (const s of sections) if (!s.hidden && s.getBoundingClientRect().top <= line) current = s;
  if (current) setOn(current.id);
};
addEventListener("scroll", () => queued || (queued = requestAnimationFrame(spy)), { passive: true });
links.forEach((a) => a.addEventListener("click", () => a.hash && ((pinned = true), setOn(a.hash.slice(1)))));
["wheel", "touchstart", "keydown"].forEach((e) => addEventListener(e, () => (pinned = false), { passive: true }));
spy();

// search shows only the sections that mention every word typed, with the words marked
const original = new Map(sections.map((s) => [s, s.innerHTML]));
const addCopyButtons = () => document.querySelectorAll("pre").forEach((pre) => pre.append(copyButton(pre)));
addCopyButtons();
const escape = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

function mark(node, pattern) {
  for (const child of [...node.childNodes]) {
    if (child.nodeType === Node.TEXT_NODE) {
      if (!child.data.match(pattern)) continue;
      const span = document.createElement("span");
      span.innerHTML = child.data
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(pattern, "<mark>$&</mark>");
      child.replaceWith(...span.childNodes);
    } else if (child.nodeType === Node.ELEMENT_NODE && !["PRE", "BUTTON"].includes(child.tagName)) {
      mark(child, pattern);
    }
  }
}

let timer;
search.addEventListener("input", () => {
  clearTimeout(timer);
  timer = setTimeout(() => {
    const words = search.value.trim().toLowerCase().split(/\s+/).filter(Boolean);
    let shown = 0;
    for (const s of sections) {
      s.innerHTML = original.get(s);
      const hit = words.every((w) => s.textContent.toLowerCase().includes(w));
      s.hidden = !hit;
      links.find((a) => a.hash === "#" + s.id).hidden = !hit;
      if (hit) shown++;
      if (hit && words.length) {
        s.querySelectorAll("details").forEach((d) => (d.open = d.textContent.toLowerCase().includes(words[0])));
        mark(s, new RegExp(words.map(escape).join("|"), "gi"));
      }
    }
    empty.hidden = shown > 0;
    addCopyButtons();
  }, 120);
});

function copyButton(pre) {
  const button = document.createElement("button");
  button.className = "copy";
  button.textContent = "Copy";
  button.addEventListener("click", async () => {
    await navigator.clipboard.writeText(pre.querySelector("code").innerText);
    button.textContent = "Copied";
    button.classList.add("done");
    setTimeout(() => {
      button.textContent = "Copy";
      button.classList.remove("done");
    }, 1400);
  });
  return button;
}

document.addEventListener("keydown", (e) => {
  if (e.key === "/" && document.activeElement !== search) {
    e.preventDefault();
    search.focus();
  }
  if (e.key === "Escape" && document.activeElement === search) {
    search.value = "";
    search.dispatchEvent(new Event("input"));
    search.blur();
  }
});
