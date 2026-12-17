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
})();
