(function () {
  'use strict';

  var modal = document.getElementById('map-picker-modal');
  if (!modal) return;

  var grid = document.getElementById('map-picker-grid');
  var scrollBox = document.getElementById('map-picker-scroll');
  var subareaSelect = document.getElementById('map-picker-subarea');
  var searchInput = document.getElementById('map-picker-search');
  var searchBtn = document.getElementById('map-picker-search-btn');
  var statusEl = document.getElementById('map-picker-status');
  var closeBtn = document.getElementById('map-picker-close');
  var titleEl = document.getElementById('map-picker-title');
  var subtitleEl = document.getElementById('map-picker-subtitle');

  var manifest = null;
  var manifestPromise = null;
  var subareas = null;
  var imageCache = new Map();
  var observer = null;
  var currentMode = 'single';
  var currentTarget = null;
  var currentSubarea = 445;
  var currentHighlightId = null;

  function fetchJson(url) {
    return fetch(url, { credentials: 'same-origin' }).then(function (res) {
      return res.json().then(function (data) {
        if (!res.ok) {
          throw new Error(data && data.error ? data.error : 'Erreur ' + res.status);
        }
        return data;
      });
    });
  }

  function loadManifest() {
    if (manifest) return Promise.resolve(manifest);
    if (!manifestPromise) {
      manifestPromise = fetchJson('/static/map-assets/grounds.json').then(function (data) {
        manifest = data;
        return data;
      });
    }
    return manifestPromise;
  }

  function loadImage(url) {
    if (!imageCache.has(url)) {
      imageCache.set(
        url,
        new Promise(function (resolve) {
          var img = new Image();
          img.onload = function () { resolve(img); };
          img.onerror = function () { resolve(null); };
          img.src = url;
        }),
      );
    }
    return imageCache.get(url);
  }

  function orth(cellId, width) {
    var t = 2 * width - 1;
    var line = Math.floor(cellId / t);
    var off = (cellId % t) % width;
    var oy = off - line;
    var ox = Math.floor((cellId + oy * (width - 1)) / width);
    return [ox, oy];
  }

  async function drawMap(canvas, data, displayWidth) {
    if (!manifest) await loadManifest();
    var baseW = data.width * 53;
    var baseH = data.height * 27;
    if (!baseW || !baseH) return;
    var scale = Math.max(0.12, Math.min(2, displayWidth / baseW));
    canvas.width = Math.max(1, Math.round(baseW * scale));
    canvas.height = Math.max(1, Math.round(baseH * scale));
    var ctx = canvas.getContext('2d');
    ctx.imageSmoothingEnabled = true;
    ctx.fillStyle = '#1d2836';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.save();
    ctx.scale(scale, scale);

    var bgAsset = manifest[String(data.backgroundNum)];
    if (bgAsset) {
      var bgImg = await loadImage(bgAsset.file);
      if (bgImg) {
        var bgX = (baseW - bgAsset.w) / 2;
        var bgY = (baseH - bgAsset.h) / 2;
        ctx.drawImage(bgImg, bgX, bgY, bgAsset.w, bgAsset.h);
      }
    }

    var cells = data.cells || [];
    var usedImages = {};
    var usedIds = new Set();
    for (var i = 0; i < cells.length; i += 4) {
      var ground = cells[i];
      if (ground !== 0 && manifest[String(ground)]) usedIds.add(ground);
    }
    await Promise.all(
      Array.from(usedIds).map(async function (groundId) {
        var asset = manifest[String(groundId)];
        if (!asset) return;
        usedImages[groundId] = await loadImage(asset.file);
      }),
    );

    for (var c = 0; c < cells.length; c += 4) {
      var g = cells[c];
      if (g === 0) continue;
      var assetData = manifest[String(g)];
      var tile = usedImages[g];
      if (!assetData || !tile) continue;
      var cellId = c / 4;
      var pos = orth(cellId, data.width);
      var cx = (pos[0] + pos[1] + 1) * 26.5;
      var cy = (pos[0] - pos[1] + 1) * 13.5;
      var rot = cells[c + 1] || 0;
      var flip = cells[c + 2] || 0;
      ctx.save();
      ctx.translate(cx, cy);
      if (rot) ctx.rotate((rot * Math.PI) / 2);
      if (flip) ctx.scale(-1, 1);
      ctx.drawImage(tile, assetData.left, assetData.top, assetData.w, assetData.h);
      ctx.restore();
    }
    ctx.restore();
  }

  function createCard(mapInfo, displayWidth, immediate) {
    var card = document.createElement('button');
    card.type = 'button';
    card.className = 'map-card';
    card.dataset.mapId = String(mapInfo.id);
    card.title = 'Carte #' + mapInfo.id + ' (' + mapInfo.width + '×' + mapInfo.height + ')';

    var canvas = document.createElement('canvas');
    canvas.className = 'map-card-canvas';
    canvas.style.width = displayWidth + 'px';
    canvas.style.height = Math.max(30, Math.round((displayWidth * (mapInfo.height * 27)) / (mapInfo.width * 53))) + 'px';
    card.appendChild(canvas);

    var label = document.createElement('span');
    label.className = 'map-card-label';
    label.textContent = '#' + mapInfo.id;
    card.appendChild(label);

    if (currentMode === 'single' && currentHighlightId === mapInfo.id) {
      card.classList.add('selected');
    }

    card.addEventListener('click', function () {
      selectMap(mapInfo, card);
    });

    var load = async function () {
      if (card.dataset.loaded === '1') return;
      card.dataset.loaded = '1';
      card.classList.add('loading');
      try {
        var data = await fetchJson('/api/maps/' + mapInfo.id);
        await drawMap(canvas, data, displayWidth);
        card.classList.remove('loading');
      } catch (err) {
        card.classList.remove('loading');
        card.classList.add('map-card-error');
        canvas.style.background = '#283447';
        label.textContent = '#' + mapInfo.id + ' (indisponible)';
      }
    };

    if (immediate) {
      load();
    } else if ('IntersectionObserver' in window) {
      card._loadMap = load;
      observer.observe(card);
    } else {
      load();
    }
    return card;
  }

  function resetObserver() {
    if (observer) {
      observer.disconnect();
      observer = null;
    }
    observer = new IntersectionObserver(
      function (entries) {
        entries.forEach(function (entry) {
          if (entry.isIntersecting) {
            observer.unobserve(entry.target);
            if (typeof entry.target._loadMap === 'function') entry.target._loadMap();
          }
        });
      },
      { root: scrollBox, rootMargin: '400px 400px' },
    );
  }

  function setStatus(text) {
    statusEl.textContent = text || '';
  }

  function clearGrid() {
    resetObserver();
    grid.innerHTML = '';
    grid.className = 'map-grid';
    grid.style.gridTemplateColumns = '';
  }

  function populateSubareas() {
    subareaSelect.innerHTML = '';
    var sorted = subareas.slice().sort(function (a, b) {
      if (a.id === 445) return -1;
      if (b.id === 445) return 1;
      return b.count - a.count || a.id - b.id;
    });
    sorted.forEach(function (group) {
      var option = document.createElement('option');
      option.value = String(group.id);
      option.textContent = group.name + ' · ' + group.count + ' carte' + (group.count > 1 ? 's' : '');
      subareaSelect.appendChild(option);
    });
  }

  async function loadSubarea(subareaId) {
    clearGrid();
    setStatus('Chargement de la zone…');
    try {
      var data = await fetchJson('/api/maps?subarea=' + encodeURIComponent(subareaId));
      currentSubarea = data.subarea;
      subareaSelect.value = String(data.subarea);
      var cols = Math.max(1, data.maxX - data.minX + 1);
      var rows = Math.max(1, data.maxY - data.minY + 1);
      var displayWidth;
      if (cols > 22) displayWidth = 86;
      else if (cols > 14) displayWidth = 110;
      else if (cols > 8) displayWidth = 140;
      else if (cols > 5) displayWidth = 170;
      else displayWidth = 220;

      grid.className = 'map-grid spatial-grid';
      grid.style.gridTemplateColumns = 'repeat(' + cols + ', ' + displayWidth + 'px)';
      grid.style.gridTemplateRows = 'repeat(' + rows + ', auto)';
      (data.maps || []).forEach(function (mapInfo) {
        var card = createCard(mapInfo, displayWidth, false);
        card.style.gridColumn = String(mapInfo.x - data.minX + 1);
        card.style.gridRow = String(data.maxY - mapInfo.y + 1);
        card.dataset.subarea = String(data.subarea);
        grid.appendChild(card);
      });
      setStatus(data.name + ' · ' + data.count + ' carte' + (data.count > 1 ? 's' : '') + ' — cliquez sur une carte pour choisir son mapId.');
      if (currentMode === 'single' && currentHighlightId) {
        var selected = grid.querySelector('.map-card.selected');
        if (selected) {
          requestAnimationFrame(function () {
            selected.scrollIntoView({ block: 'center', inline: 'center', behavior: 'smooth' });
          });
        }
      }
    } catch (err) {
      setStatus('Impossible de charger la zone : ' + err.message);
    }
  }

  async function showMapById(id) {
    var numeric = String(id || '').replace(/\D+/g, '');
    if (!numeric) {
      setStatus('Entrez un identifiant de carte valide.');
      return;
    }
    clearGrid();
    setStatus('Chargement de la carte #' + numeric + '…');
    try {
      var data = await fetchJson('/api/maps/' + numeric);
      currentHighlightId = data.id;
      currentSubarea = data.subarea;
      subareaSelect.value = String(data.subarea);
      grid.className = 'map-grid search-grid';
      var displayWidth = Math.min(520, Math.max(260, scrollBox.clientWidth - 80));
      var card = createCard(
        { id: data.id, width: data.width, height: data.height },
        displayWidth,
        true,
      );
      card.classList.add('map-card-single');
      grid.appendChild(card);
      setStatus(
        'Carte #' + data.id + ' · ' + data.subareaName + ' · ' +
        data.width + '×' + data.height + ' — cliquez sur la carte pour la sélectionner.',
      );
      requestAnimationFrame(function () {
        var canvas = card.querySelector('canvas');
        if (canvas) canvas.style.width = displayWidth + 'px';
      });
    } catch (err) {
      setStatus('Carte introuvable ou indisponible : ' + err.message);
    }
  }

  function parseRouteIds(value) {
    return String(value || '')
      .split(/[\s,;]+/)
      .map(function (part) { return part.trim(); })
      .filter(function (part) { return /^\d+$/.test(part); });
  }

  function selectMap(mapInfo, card) {
    if (!currentTarget) return;
    if (currentMode === 'route') {
      var ids = parseRouteIds(currentTarget.value);
      if (ids.indexOf(String(mapInfo.id)) === -1) {
        ids.push(String(mapInfo.id));
      }
      currentTarget.value = ids.join(', ');
      currentTarget.dispatchEvent(new Event('input', { bubbles: true }));
      currentTarget.dispatchEvent(new Event('change', { bubbles: true }));
      grid.querySelectorAll('.map-card.selected').forEach(function (el) {
        el.classList.remove('selected');
      });
      card.classList.add('selected');
      setStatus('Carte #' + mapInfo.id + ' ajoutée à la route (' + ids.length + ' carte' + (ids.length > 1 ? 's' : '') + '). Continuez ou fermez.');
      return;
    }
    currentTarget.value = String(mapInfo.id);
    currentTarget.dispatchEvent(new Event('input', { bubbles: true }));
    currentTarget.dispatchEvent(new Event('change', { bubbles: true }));
    closeModal();
  }

  function closeModal() {
    modal.hidden = true;
    document.body.classList.remove('map-modal-open');
    if (observer) {
      observer.disconnect();
      observer = null;
    }
  }

  async function openModal(mode, target) {
    currentMode = mode === 'route' ? 'route' : 'single';
    currentTarget = target;
    currentHighlightId = null;
    modal.hidden = false;
    document.body.classList.add('map-modal-open');
    if (currentMode === 'route') {
      titleEl.textContent = 'Ajouter des cartes à la route';
      subtitleEl.textContent = 'Cliquez sur les cartes du jeu à ajouter à la route, dans l’ordre du trajet.';
    } else {
      titleEl.textContent = 'Choisir une carte';
      subtitleEl.textContent = 'Cliquez sur une carte du jeu pour renseigner son mapId automatiquement.';
    }
    searchInput.value = '';
    setStatus('Chargement…');
    try {
      await loadManifest();
      if (!subareas) {
        var data = await fetchJson('/api/maps/subareas');
        subareas = data.subareas || [];
        populateSubareas();
      }
    } catch (err) {
      setStatus('Impossible de charger les cartes : ' + err.message);
      return;
    }

    var initialId = null;
    if (currentMode === 'single' && target && /^\d+$/.test(String(target.value || '').trim())) {
      initialId = Number.parseInt(target.value.trim(), 10);
      currentHighlightId = initialId;
      try {
        var info = await fetchJson('/api/maps/' + initialId);
        currentSubarea = info.subarea;
      } catch (err) {
        initialId = null;
      }
    }
    if (subareas.some(function (group) { return group.id === currentSubarea; })) {
      subareaSelect.value = String(currentSubarea);
      await loadSubarea(currentSubarea);
    } else if (subareas.length) {
      subareaSelect.value = String(subareas[0].id);
      await loadSubarea(subareas[0].id);
    }
  }

  document.querySelectorAll('[data-map-picker]').forEach(function (button) {
    button.addEventListener('click', function () {
      var targetSelector = button.getAttribute('data-target');
      var target = targetSelector ? document.querySelector(targetSelector) : null;
      if (!target) return;
      openModal(button.getAttribute('data-map-picker'), target);
    });
  });

  closeBtn.addEventListener('click', closeModal);
  modal.addEventListener('click', function (event) {
    if (event.target === modal) closeModal();
  });
  document.addEventListener('keydown', function (event) {
    if (event.key === 'Escape' && !modal.hidden) closeModal();
  });
  subareaSelect.addEventListener('change', function () {
    currentHighlightId = null;
    loadSubarea(subareaSelect.value);
  });
  searchBtn.addEventListener('click', function () {
    showMapById(searchInput.value);
  });
  searchInput.addEventListener('keydown', function (event) {
    if (event.key === 'Enter') {
      event.preventDefault();
      showMapById(searchInput.value);
    }
  });
})();
