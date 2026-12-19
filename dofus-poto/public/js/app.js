(function () {
  'use strict';

  // Confirmation avant les actions destructrices.
  document.querySelectorAll('form[data-confirm]').forEach(function (form) {
    form.addEventListener('submit', function (event) {
      var message = form.getAttribute('data-confirm') || 'Confirmer cette action ?';
      if (!window.confirm(message)) {
        event.preventDefault();
      }
    });
  });

  // Aperçu des couleurs du bot.
  document.querySelectorAll('[data-color-input]').forEach(function (input) {
    var wrap = input.closest('.color-input-wrap');
    var preview = wrap ? wrap.querySelector('[data-color-preview]') : null;
    if (!preview) return;
    function refresh() {
      var value = input.value.trim().replace(/^#/, '');
      if (/^[0-9a-fA-F]{6}$/.test(value)) {
        preview.style.background = '#' + value;
        preview.classList.add('has-color');
      } else {
        preview.style.background = '';
        preview.classList.remove('has-color');
      }
    }
    input.addEventListener('input', refresh);
    refresh();
  });

  // Formulaire bot : affichage conditionnel des champs voyageur / convoi.
  var traveler = document.getElementById('traveler-check');
  var teleportBack = document.getElementById('teleport-back-check');
  var staticFields = document.getElementById('static-fields');
  var travelerFields = document.getElementById('traveler-fields');
  var convoyFields = document.getElementById('convoy-fields');

  if (traveler && staticFields && travelerFields) {
    var refreshBotFields = function () {
      var isTraveler = traveler.checked;
      staticFields.style.display = isTraveler ? 'none' : '';
      travelerFields.style.display = isTraveler ? '' : 'none';
      if (convoyFields && teleportBack) {
        convoyFields.style.display = teleportBack.checked ? '' : 'none';
      }
    };
    traveler.addEventListener('change', refreshBotFields);
    if (teleportBack) teleportBack.addEventListener('change', refreshBotFields);
    refreshBotFields();
  }

  // Formulaire sort : activation des niveaux 5 et 6.
  document.querySelectorAll('[data-spell-level]').forEach(function (card) {
    var modeInput = card.querySelector('[data-level-mode]');
    var editor = card.querySelector('[data-level-editor]');
    var checkbox = card.querySelector('[data-level-enabled]');
    if (!modeInput || !editor || !checkbox) return;

    var onMode = card.getAttribute('data-on-mode') || 'structured';

    function syncLevel() {
      var enabled = checkbox.checked;
      card.classList.toggle('is-absent', !enabled);
      editor.hidden = !enabled;
      if (enabled) {
        if (modeInput.value === 'absent') modeInput.value = onMode;
      } else {
        if (modeInput.value !== 'absent') {
          onMode = modeInput.value;
          card.setAttribute('data-on-mode', onMode);
        }
        modeInput.value = 'absent';
      }
      editor.querySelectorAll('input, select, textarea').forEach(function (control) {
        control.disabled = !enabled;
      });
    }

    checkbox.addEventListener('change', syncLevel);
    syncLevel();
  });

  // Formulaire sort : ajout / suppression de lignes d'effets.
  var effectTemplate = document.getElementById('spell-effect-template');

  function bindEffectRow(row) {
    var remove = row.querySelector('[data-remove-effect]');
    if (remove) {
      remove.addEventListener('click', function () {
        row.remove();
      });
    }
  }

  document.querySelectorAll('[data-effect-row]').forEach(bindEffectRow);

  document.querySelectorAll('[data-add-effect]').forEach(function (button) {
    button.addEventListener('click', function () {
      if (!effectTemplate || !effectTemplate.content) return;
      var prefix = button.getAttribute('data-prefix');
      var targetId = button.getAttribute('data-target');
      var list = targetId ? document.getElementById(targetId) : null;
      if (!prefix || !list) return;

      var fragment = effectTemplate.content.cloneNode(true);
      var row = fragment.querySelector('[data-effect-row]');
      if (!row) return;
      row.querySelectorAll('[name]').forEach(function (field) {
        field.name = field.name.replace('__EFF__', prefix);
      });
      list.appendChild(fragment);
      bindEffectRow(row);
      var firstField = row.querySelector('select, input');
      if (firstField) firstField.focus();
    });
  });
})();
