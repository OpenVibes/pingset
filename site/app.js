(() => {
  "use strict";

  const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  let tabHidden = document.hidden;

  document.addEventListener("visibilitychange", () => {
    tabHidden = document.hidden;
  });

  // ------------------------------------------------------------------
  // 1. Hero pointer-reactive signal dot-grid canvas
  // ------------------------------------------------------------------
  const canvas = document.getElementById("hero-canvas");
  if (canvas) {
    const ctx = canvas.getContext("2d");
    let width = 0;
    let height = 0;
    let dpr = 1;
    let pointer = { x: -9999, y: -9999, active: false };
    let rafId = null;
    let heroVisible = true;
    let tick = 0;

    function resize() {
      const rect = canvas.getBoundingClientRect();
      dpr = Math.min(window.devicePixelRatio || 1, 2);
      width = Math.max(1, Math.floor(rect.width));
      height = Math.max(1, Math.floor(rect.height));
      canvas.width = width * dpr;
      canvas.height = height * dpr;
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      drawFrame();
    }

    function drawFrame() {
      ctx.clearRect(0, 0, width, height);
      const gap = 30;
      const cols = Math.ceil(width / gap) + 1;
      const rows = Math.ceil(height / gap) + 1;
      const radius = 150;

      for (let r = 0; r < rows; r++) {
        const y = r * gap + 12;
        for (let c = 0; c < cols; c++) {
          const x = c * gap + 12;
          let alpha = 0.1;
          let size = 1.25;

          if (!reducedMotion) {
            const wave = Math.sin(c * 0.35 + r * 0.25 + tick * 0.018);
            alpha += (wave + 1) * 0.035;
          }

          if (pointer.active) {
            const dx = x - pointer.x;
            const dy = y - pointer.y;
            const dist = Math.hypot(dx, dy);
            if (dist < radius) {
              const factor = 1 - dist / radius;
              alpha += factor * 0.55;
              size += factor * 1.4;
            }
          }

          ctx.fillStyle = `rgba(20, 184, 166, ${alpha.toFixed(3)})`;
          ctx.beginPath();
          ctx.arc(x, y, size, 0, Math.PI * 2);
          ctx.fill();
        }
      }
    }

    function loop() {
      if (reducedMotion || tabHidden || !heroVisible) {
        rafId = null;
        return;
      }
      tick += 1;
      drawFrame();
      rafId = requestAnimationFrame(loop);
    }

    function startLoop() {
      if (reducedMotion || rafId || tabHidden || !heroVisible) return;
      rafId = requestAnimationFrame(loop);
    }

    const heroSection = canvas.closest(".hero");
    if (heroSection && "IntersectionObserver" in window) {
      new IntersectionObserver(
        (entries) => {
          heroVisible = entries[0].isIntersecting;
          if (heroVisible) startLoop();
        },
        { threshold: 0.05 }
      ).observe(heroSection);
    }

    heroSection?.addEventListener("pointermove", (e) => {
      const rect = canvas.getBoundingClientRect();
      pointer.x = e.clientX - rect.left;
      pointer.y = e.clientY - rect.top;
      pointer.active = true;
      if (reducedMotion) drawFrame();
    });

    heroSection?.addEventListener("pointerleave", () => {
      pointer.active = false;
      if (reducedMotion) drawFrame();
    });

    document.addEventListener("visibilitychange", () => {
      if (!document.hidden && heroVisible) startLoop();
    });

    window.addEventListener("resize", resize);
    resize();
    startLoop();
  }

  // ------------------------------------------------------------------
  // 2. Hero headline swapping/scrambling word
  // ------------------------------------------------------------------
  const swapEl = document.getElementById("swap-word");
  if (swapEl && !reducedMotion) {
    const words = (swapEl.dataset.words || "").split("|").filter(Boolean);
    const chars = "abcdefghijklmnopqrstuvwxyz";
    let idx = 0;

    function scrambleTo(target) {
      let frame = 0;
      const total = 10;
      const timer = setInterval(() => {
        frame += 1;
        const revealed = Math.floor((frame / total) * target.length);
        let out = "";
        for (let i = 0; i < target.length; i++) {
          if (i < revealed || target[i] === " " || target[i] === ".") {
            out += target[i];
          } else {
            out += chars[(frame * 7 + i * 13) % chars.length];
          }
        }
        swapEl.textContent = out;
        if (frame >= total) {
          clearInterval(timer);
          swapEl.textContent = target;
        }
      }, 22);
    }

    if (words.length > 1) {
      setInterval(() => {
        if (tabHidden) return;
        idx = (idx + 1) % words.length;
        scrambleTo(words[idx]);
      }, 4200);
    }
  }

  // ------------------------------------------------------------------
  // 3. Mock window 3D hover tilt & feature card spotlight/tilt
  // ------------------------------------------------------------------
  const canHover = window.matchMedia("(hover: hover) and (pointer: fine)").matches;
  const mockWindow = document.getElementById("mock-window");
  if (mockWindow && canHover && !reducedMotion) {
    mockWindow.addEventListener("pointermove", (e) => {
      const rect = mockWindow.getBoundingClientRect();
      const px = (e.clientX - rect.left) / rect.width - 0.5;
      const py = (e.clientY - rect.top) / rect.height - 0.5;
      mockWindow.style.transform = `rotateX(${(-py * 4.5).toFixed(2)}deg) rotateY(${(px * 5.5).toFixed(2)}deg)`;
    });
    mockWindow.addEventListener("pointerleave", () => {
      mockWindow.style.transform = "";
    });
  }

  if (canHover && !reducedMotion) {
    document.querySelectorAll(".tilt-card").forEach((card) => {
      card.addEventListener("pointermove", (e) => {
        const rect = card.getBoundingClientRect();
        const x = e.clientX - rect.left;
        const y = e.clientY - rect.top;
        card.style.setProperty("--mx", `${x}px`);
        card.style.setProperty("--my", `${y}px`);
        const px = x / rect.width - 0.5;
        const py = y / rect.height - 0.5;
        card.style.transform = `perspective(700px) rotateX(${(-py * 4).toFixed(2)}deg) rotateY(${(px * 4).toFixed(2)}deg) translateY(-2px)`;
      });
      card.addEventListener("pointerleave", () => {
        card.style.transform = "";
      });
    });
  }

  // ------------------------------------------------------------------
  // 4. Interactive Live Mock (Chats, Calls, Stickers)
  // ------------------------------------------------------------------
  const threads = {
    trip: {
      title: "Weekend trip",
      sub: "4 members · 2 online",
      pinned: "Sara: I’ll bring the board games",
      messages: [
        {
          author: "You",
          mine: true,
          body: "Plan for Saturday is in the PDF, shout if anything’s off.",
          file: "PDF · trip-plan.pdf · 598 B",
          reactions: [],
        },
        {
          author: "Tom Weiss",
          body: "Can someone grab firewood on the way?",
          reactions: [],
        },
        {
          author: "Leo Park",
          body: "On it, I’m driving past the shop anyway.",
          reactions: [{ emoji: "👍", count: 2, liked: true }],
        },
      ],
    },
    leo: {
      title: "Leo Park",
      sub: "Online · tailnet direct",
      pinned: "Voice note · 0:24",
      messages: [
        {
          author: "Leo Park",
          body: "Audio over WireGuard was super clean on that last call.",
          file: "AUDIO · voice-note.wav · 94 KB",
          reactions: [{ emoji: "🎙️", count: 1, liked: false }],
        },
        {
          author: "You",
          mine: true,
          body: "Call me tonight? I’ll tell you about the cabin route.",
          reactions: [],
        },
      ],
    },
    tom: {
      title: "Tom Weiss",
      sub: "Last seen 8m ago · Disappearing off",
      pinned: "Synth listing link",
      messages: [
        {
          author: "Tom Weiss",
          body: "Found a cheap Juno-style synth, worth it?",
          reactions: [{ emoji: "🔥", count: 1, liked: false }],
        },
      ],
    },
  };

  let activeThread = "trip";
  let demoPaused = reducedMotion;
  let typingTimer = null;
  let callSeconds = 89;
  let mockVisible = true;

  const streamEl = document.getElementById("msg-stream");
  const titleEl = document.getElementById("room-title");
  const subEl = document.getElementById("room-sub");
  const pinnedEl = document.getElementById("pinned-text");
  const typingLine = document.getElementById("typing-line");
  const composerForm = document.getElementById("mock-composer");
  const composerInput = document.getElementById("mock-input");
  const demoToggle = document.getElementById("demo-toggle");

  function renderMessages() {
    if (!streamEl) return;
    const thread = threads[activeThread];
    titleEl.textContent = thread.title;
    subEl.textContent = thread.sub;
    pinnedEl.textContent = thread.pinned;
    composerInput.placeholder = `Message ${thread.title}…`;

    streamEl.innerHTML = "";
    thread.messages.forEach((msg) => {
      const el = document.createElement("div");
      el.className = "m-bubble" + (msg.mine ? " is-mine" : "");

      if (!msg.mine) {
        const sender = document.createElement("span");
        sender.className = "m-sender";
        sender.textContent = msg.author;
        el.appendChild(sender);
      }

      const body = document.createElement("div");
      body.textContent = msg.body;
      el.appendChild(body);

      if (msg.file) {
        const file = document.createElement("div");
        file.className = "m-file";
        file.textContent = msg.file;
        el.appendChild(file);
      }

      if (msg.reactions && msg.reactions.length) {
        const row = document.createElement("div");
        row.className = "m-reacts";
        msg.reactions.forEach((r) => {
          const btn = document.createElement("button");
          btn.type = "button";
          btn.className = "react-btn" + (r.liked ? " is-liked" : "");
          btn.textContent = `${r.emoji} ${r.count}`;
          btn.addEventListener("click", () => {
            r.liked = !r.liked;
            r.count += r.liked ? 1 : -1;
            renderMessages();
          });
          row.appendChild(btn);
        });
        el.appendChild(row);
      }

      streamEl.appendChild(el);
    });

    streamEl.scrollTop = streamEl.scrollHeight;
  }

  document.querySelectorAll(".thread-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      document.querySelectorAll(".thread-btn").forEach((b) => b.classList.remove("is-selected"));
      btn.classList.add("is-selected");
      activeThread = btn.dataset.thread;
      renderMessages();
    });
  });

  composerForm?.addEventListener("submit", (e) => {
    e.preventDefault();
    const text = composerInput.value.trim();
    if (!text) return;
    threads[activeThread].messages.push({ author: "You", mine: true, body: text, reactions: [] });
    composerInput.value = "";
    renderMessages();
  });

  const mockTabs = document.querySelectorAll(".mock-tab");
  const mockPanels = {
    chats: document.getElementById("mock-panel-chats"),
    call: document.getElementById("mock-panel-call"),
    stickers: document.getElementById("mock-panel-stickers"),
  };

  function setMockMode(mode) {
    mockTabs.forEach((t) => {
      const active = t.dataset.mode === mode;
      t.classList.toggle("is-active", active);
      t.setAttribute("aria-selected", String(active));
    });
    Object.entries(mockPanels).forEach(([k, p]) => {
      if (!p) return;
      p.hidden = k !== mode;
      p.classList.toggle("is-active", k === mode);
    });
  }

  mockTabs.forEach((t) => t.addEventListener("click", () => setMockMode(t.dataset.mode)));
  document.getElementById("jump-call")?.addEventListener("click", () => setMockMode("call"));
  document.getElementById("btn-end")?.addEventListener("click", () => setMockMode("chats"));

  document.querySelectorAll(".sv-item").forEach((btn) => {
    btn.addEventListener("click", () => {
      threads[activeThread].messages.push({
        author: "You",
        mine: true,
        body: btn.dataset.sticker,
        reactions: [],
      });
      setMockMode("chats");
      renderMessages();
    });
  });

  const btnMute = document.getElementById("btn-mute");
  const btnCam = document.getElementById("btn-cam");
  const selfState = document.getElementById("self-state");
  const callClock = document.getElementById("call-clock");

  function syncCallSelf() {
    const muted = btnMute?.getAttribute("aria-pressed") === "true";
    const camOff = btnCam?.getAttribute("aria-pressed") === "true";
    if (selfState) {
      selfState.textContent = `${muted ? "Muted" : "Mic on"} · ${camOff ? "Cam off" : "Cam on"}`;
    }
  }

  btnMute?.addEventListener("click", () => {
    const next = btnMute.getAttribute("aria-pressed") !== "true";
    btnMute.setAttribute("aria-pressed", String(next));
    btnMute.textContent = next ? "Unmute" : "Mute";
    syncCallSelf();
  });

  btnCam?.addEventListener("click", () => {
    const next = btnCam.getAttribute("aria-pressed") !== "true";
    btnCam.setAttribute("aria-pressed", String(next));
    btnCam.textContent = next ? "Camera on" : "Camera off";
    syncCallSelf();
  });

  setInterval(() => {
    if (demoPaused || tabHidden || !mockVisible) return;
    callSeconds += 1;
    const m = String(Math.floor(callSeconds / 60)).padStart(2, "0");
    const s = String(callSeconds % 60).padStart(2, "0");
    if (callClock) callClock.textContent = `${m}:${s}`;
  }, 1000);

  function scheduleTyping() {
    clearTimeout(typingTimer);
    if (demoPaused || !typingLine) {
      if (typingLine) typingLine.hidden = true;
      return;
    }
    typingTimer = setTimeout(() => {
      if (demoPaused || tabHidden || !mockVisible) {
        scheduleTyping();
        return;
      }
      typingLine.hidden = false;
      typingTimer = setTimeout(() => {
        typingLine.hidden = true;
        scheduleTyping();
      }, 2400);
    }, 3800);
  }

  function syncDemoBtn() {
    if (!demoToggle) return;
    demoToggle.textContent = demoPaused ? "Play" : "Pause";
    demoToggle.setAttribute("aria-pressed", String(demoPaused));
  }

  demoToggle?.addEventListener("click", () => {
    demoPaused = !demoPaused;
    syncDemoBtn();
    scheduleTyping();
  });

  if (mockWindow && "IntersectionObserver" in window) {
    new IntersectionObserver(
      (entries) => {
        mockVisible = entries[0].isIntersecting;
      },
      { threshold: 0.1 }
    ).observe(mockWindow);
  }

  renderMessages();
  syncDemoBtn();
  scheduleTyping();

  // ------------------------------------------------------------------
  // 5. Screens filter tabs
  // ------------------------------------------------------------------
  const screenTabs = document.querySelectorAll(".screen-tab");
  const screenPanels = {
    chats: document.getElementById("spanel-chats"),
    calls: document.getElementById("spanel-calls"),
    media: document.getElementById("spanel-media"),
    admin: document.getElementById("spanel-admin"),
  };

  screenTabs.forEach((tab) => {
    tab.addEventListener("click", () => {
      const target = tab.dataset.screen;
      screenTabs.forEach((t) => {
        const active = t.dataset.screen === target;
        t.classList.toggle("is-active", active);
        t.setAttribute("aria-selected", String(active));
      });
      Object.entries(screenPanels).forEach(([k, p]) => {
        if (!p) return;
        p.hidden = k !== target;
        p.classList.toggle("is-active", k === target);
      });
    });
  });

  // ------------------------------------------------------------------
  // 6. Copy buttons (Clipboard API + plain-HTTP textarea fallback)
  // ------------------------------------------------------------------
  async function copyText(text) {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text);
      return true;
    }
    const ta = document.createElement("textarea");
    ta.value = text;
    ta.setAttribute("readonly", "");
    ta.style.position = "fixed";
    ta.style.opacity = "0";
    document.body.appendChild(ta);
    ta.select();
    const ok = document.execCommand("copy");
    document.body.removeChild(ta);
    return ok;
  }

  document.querySelectorAll(".copy-btn").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const text = btn.dataset.copy || "";
      try {
        await copyText(text);
        btn.textContent = "Copied";
        setTimeout(() => {
          btn.textContent = "Copy";
        }, 1600);
      } catch {
        btn.textContent = "Select text";
      }
    });
  });

  // ------------------------------------------------------------------
  // 7. Scroll reveal & count-up stats
  // ------------------------------------------------------------------
  function animateCount(el) {
    const target = Number(el.dataset.count || 0);
    if (reducedMotion || target === 0) {
      el.textContent = String(target);
      return;
    }
    const start = performance.now();
    const duration = 520;
    function step(now) {
      const p = Math.min(1, (now - start) / duration);
      const eased = 1 - Math.pow(1 - p, 3);
      el.textContent = String(Math.round(target * eased));
      if (p < 1) requestAnimationFrame(step);
    }
    requestAnimationFrame(step);
  }

  if (!reducedMotion && "IntersectionObserver" in window) {
    const reveals = document.querySelectorAll(".reveal");
    reveals.forEach((el) => el.classList.add("is-hidden"));

    const io = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (!entry.isIntersecting) return;
          entry.target.classList.remove("is-hidden");
          entry.target.classList.add("is-visible");
          entry.target.querySelectorAll("[data-count]").forEach(animateCount);
          io.unobserve(entry.target);
        });
      },
      { threshold: 0.12 }
    );
    reveals.forEach((el) => io.observe(el));
  }

  // ------------------------------------------------------------------
  // 8. Launch film player overlay & fallback
  // ------------------------------------------------------------------
  const filmStage = document.getElementById("film-stage");
  const filmVideo = document.getElementById("film-video");
  const filmPlay = document.getElementById("film-play");
  const filmFallback = document.getElementById("film-fallback");
  if (filmStage && filmVideo && filmPlay) {
    const showFallback = () => {
      filmStage.classList.remove("is-playing");
      if (filmFallback) filmFallback.hidden = false;
    };
    filmPlay.addEventListener("click", () => {
      if (filmFallback) filmFallback.hidden = true;
      const p = filmVideo.play();
      if (p && typeof p.catch === "function") {
        p.catch(() => showFallback());
      }
    });
    filmVideo.addEventListener("play", () => filmStage.classList.add("is-playing"));
    filmVideo.addEventListener("ended", () => filmStage.classList.remove("is-playing"));
    filmVideo.addEventListener("error", showFallback);
    filmVideo.querySelector("source")?.addEventListener("error", showFallback);
  }
})();
