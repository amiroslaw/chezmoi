
local M = {}

---------------------------------------------------------------------------
-- symbol or paragraph jump
---------------------------------------------------------------------------


-- Jump to the next/previous symbol (LSP document symbols, then Treesitter),
-- falling back to the native paragraph motions `}` and `{`.

local defaults = {
  timeout_ms = 500, -- max wait for the LSP documentSymbol request
  -- Treesitter node types counted as symbols (exact match).
  -- Extend this list for languages you use.
  ts_node_types = {
    'function_definition',
    'function_declaration',
    'function_item',
    'method_definition',
    'method_declaration',
    'class_definition',
    'class_declaration',
    'interface_declaration',
    'struct_item',
    'impl_item',
    'defn', -- clojure (list_lit based grammars may differ)
  },
  -- If true, any node whose type contains "function", "method" or "class"
  -- is also counted (looser, noisier).
  ts_loose_match = false,
}

local config = vim.deepcopy(defaults)
M.config = config -- tweak at runtime, e.g. require('symbol_jump').config.timeout_ms = 300

local function collect_lsp(bufnr, out)
  local clients = vim.lsp.get_clients { bufnr = bufnr, method = 'textDocument/documentSymbol' }
  if #clients == 0 then return end

  local params = { textDocument = vim.lsp.util.make_text_document_params(bufnr) }
  local res = vim.lsp.buf_request_sync(bufnr, 'textDocument/documentSymbol', params, config.timeout_ms)
  if not res then return end

  local function flatten(list)
    for _, s in ipairs(list) do
      -- DocumentSymbol: selectionRange/range; SymbolInformation: location.range
      local r = s.selectionRange or s.range or (s.location and s.location.range)
      if r then out[#out + 1] = { r.start.line + 1, r.start.character } end
      if s.children then flatten(s.children) end
    end
  end

  for _, r in pairs(res) do
    if r.result then flatten(r.result) end
  end
end

local function collect_ts(bufnr, out)
  local ok, parser = pcall(vim.treesitter.get_parser, bufnr)
  if not ok or not parser then return end
  local tree = parser:parse()[1]
  if not tree then return end

  local wanted = {}
  for _, t in ipairs(config.ts_node_types) do wanted[t] = true end

  local function is_symbol(t)
    if wanted[t] then return true end
    return config.ts_loose_match and (t:match 'function' or t:match 'method' or t:match 'class') ~= nil
  end

  local function walk(node)
    if is_symbol(node:type()) then
      local row, col = node:start()
      out[#out + 1] = { row + 1, col }
    end
    for child in node:iter_children() do
      walk(child)
    end
  end
  walk(tree:root())
end

local function get_symbols(bufnr)
  local out = {}
  collect_lsp(bufnr, out)
  if #out == 0 then collect_ts(bufnr, out) end
  table.sort(out, function(a, b)
    return a[1] < b[1] or (a[1] == b[1] and a[2] < b[2])
  end)
  return out
end

---------------------------------------------------------------------------
-- Jumping
---------------------------------------------------------------------------

local function paragraph(direction, count)
  vim.cmd('normal! ' .. count .. (direction == 'next' and '}' or '{'))
end

--- Jump to the next/previous symbol, or paragraph if there are none.
---@param direction 'next'|'prev'
function M.symbol_jump(direction)
return function() 
  local count = vim.v.count1
  local symbols = get_symbols(0)

  if #symbols == 0 then
    return paragraph(direction, count)
  end

  local pos = vim.api.nvim_win_get_cursor(0)
  local line, col = pos[1], pos[2]
  local target

  for _ = 1, count do
    target = nil
    if direction == 'next' then
      for _, s in ipairs(symbols) do
        if s[1] > line or (s[1] == line and s[2] > col) then
          target = s
          break
        end
      end
    else
      for i = #symbols, 1, -1 do
        local s = symbols[i]
        if s[1] < line or (s[1] == line and s[2] < col) then
          target = s
          break
        end
      end
    end
    if not target then break end
    line, col = target[1], target[2]
  end

  if target then
    vim.cmd "normal! m'" -- add to jumplist so <C-o> returns
    vim.api.nvim_win_set_cursor(0, { line, col })
  else
    -- no more symbols in that direction
    paragraph(direction, count)
  end
end
end

---------------------------------------------------------------------------
-- Convenience wrappers (use these directly in keymaps)
---------------------------------------------------------------------------

-- function M.next() M.symbol_jump 'next' end
-- function M.prev() M.symbol_jump 'prev' end

return M
