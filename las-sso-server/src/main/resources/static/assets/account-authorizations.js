(() => {
  "use strict";

  const csrf = document.getElementById("authorization-csrf");
  const dialog = document.getElementById("authorization-revoke-dialog");
  const form = document.getElementById("authorization-revoke-form");
  if (!csrf || !dialog || !form) return;

  const clientName = document.getElementById("authorization-client-name");
  const error = document.getElementById("authorization-dialog-error");
  const submit = document.getElementById("authorization-dialog-submit");
  const cancel = document.getElementById("authorization-dialog-cancel");
  const list = document.getElementById("authorization-list");
  const message = document.getElementById("authorization-message");
  let pendingButton = null;

  function setBusy(busy) {
    submit.disabled = busy;
    cancel.disabled = busy;
    submit.setAttribute("aria-busy", busy ? "true" : "false");
    submit.textContent = busy ? "撤销中…" : "确认撤销";
  }

  document.querySelectorAll(".authorization-revoke").forEach((button) => {
    button.addEventListener("click", () => {
      pendingButton = button;
      clientName.textContent = button.dataset.clientName || button.dataset.clientId;
      error.textContent = "";
      dialog.showModal();
      submit.focus({ preventScroll: true });
    });
  });

  cancel.addEventListener("click", () => dialog.close());
  dialog.addEventListener("cancel", (event) => {
    if (submit.disabled) event.preventDefault();
  });

  form.addEventListener("submit", async (event) => {
    event.preventDefault();
    if (!pendingButton || submit.disabled) return;
    setBusy(true);
    error.textContent = "";
    try {
      const response = await fetch(
        `/api/v1/me/authorizations/${encodeURIComponent(pendingButton.dataset.clientId)}`,
        {
          method: "DELETE",
          credentials: "same-origin",
          headers: {
            Accept: "application/json",
            [csrf.dataset.header]: csrf.value
          }
        });
      if (response.status !== 204) {
        let problem = {};
        try { problem = await response.json(); } catch { /* status fallback */ }
        throw new Error(problem.detail || "请求失败，请刷新页面后重试。");
      }
    } catch (failure) {
      error.textContent = failure.message;
      setBusy(false);
      return;
    }

    dialog.close();
    pendingButton.closest(".authorization-item").remove();
    pendingButton = null;
    setBusy(false);
    const remaining = list.childElementCount;
    document.getElementById("authorization-count").textContent = remaining;
    list.hidden = remaining === 0;
    document.getElementById("authorization-empty").hidden = remaining !== 0;
    message.hidden = false;
    message.focus();
  });
})();
