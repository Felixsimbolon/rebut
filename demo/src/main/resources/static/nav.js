// Keeps ?fixture on the links of the top nav, so a simulated visit stays simulated from page to page.
(function () {
  var search = location.search;
  if (!search) return;
  var links = document.querySelectorAll(".site-nav a");
  for (var i = 0; i < links.length; i++) {
    var href = links[i].getAttribute("href");
    if (href && href.indexOf("?") === -1 && href.indexOf("#") === -1) links[i].setAttribute("href", href + search);
  }
})();
