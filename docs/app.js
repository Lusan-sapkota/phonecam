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
const addCopyButtons = (root) => root.querySelectorAll("pre").forEach((pre) => pre.append(copyButton(pre)));
addCopyButtons(document);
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
    sections.forEach(addCopyButtons);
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

const dialog = document.querySelector(".dl");
if (dialog) {
  const tabs = [...dialog.querySelectorAll("[role=tab]")];
  const select = (tab) => {
    for (const t of tabs) {
      const on = t === tab;
      t.setAttribute("aria-selected", on);
      t.tabIndex = on ? 0 : -1;
      document.getElementById(t.getAttribute("aria-controls")).hidden = !on;
    }
  };
  tabs.forEach((t) => {
    t.addEventListener("click", () => select(t));
    t.addEventListener("keydown", (e) => {
      const step = { ArrowRight: 1, ArrowLeft: -1 }[e.key];
      if (!step) return;
      const next = tabs[(tabs.indexOf(t) + step + tabs.length) % tabs.length];
      select(next);
      next.focus();
    });
  });
  // a phone sees its own downloads first
  if (/android/i.test(navigator.userAgent)) {
    const android = tabs.find((t) => t.id === "tab-android");
    android.parentElement.prepend(android);
    tabs.unshift(tabs.splice(tabs.indexOf(android), 1)[0]);
    select(android);
  }
  document.querySelectorAll("[data-download]").forEach((a) =>
    a.addEventListener("click", (e) => {
      e.preventDefault();
      dialog.showModal();
    }),
  );
  dialog.querySelector(".close").addEventListener("click", () => dialog.close());
  dialog.addEventListener("click", (e) => {
    const r = dialog.getBoundingClientRect();
    const outside = e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
    if ((outside && e.target === dialog) || e.target.closest("a[href^='#']")) dialog.close();
  });
  dialog.querySelectorAll("[data-copy]").forEach((button) =>
    button.addEventListener("click", async () => {
      await navigator.clipboard.writeText(button.dataset.copy);
      const label = button.getAttribute("aria-label");
      button.classList.add("done");
      button.setAttribute("aria-label", "Link copied");
      setTimeout(() => {
        button.classList.remove("done");
        button.setAttribute("aria-label", label);
      }, 1400);
    }),
  );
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
