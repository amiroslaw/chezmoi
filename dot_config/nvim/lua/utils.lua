-- If a function accept a parameter, you should wrap the return in a new function.
-- utils.copy_ref({}),
local M = {}

--------------------------------------------------
--              selection wrapper               --
--------------------------------------------------
local function has_ts_parser()
  local ok, parser = pcall(vim.treesitter.get_parser, 0)
  return ok and parser ~= nil
end

local orig_pos = nil
local para_count = 0

local function select_paragraphs(count)
  -- Exit visual mode cleanly first so repeated keys never misfire as 'p' (put)
  vim.cmd('normal! \27')
  if orig_pos then
    vim.api.nvim_win_set_cursor(0, orig_pos)
  end

  -- Select current inner paragraph
  vim.cmd('normal! vip')

  -- Extend down by (count - 1) additional paragraphs
  if count > 1 then
    vim.cmd('normal! ' .. (count - 1) .. '}')
  end
end

function M.expand_selection()
  if has_ts_parser() then
    require('vim.treesitter._select').select_parent(vim.v.count1)
    return
  end

  local mode = vim.fn.mode()
  if mode == 'n' then
    orig_pos = vim.api.nvim_win_get_cursor(0)
    para_count = 1
  else
    para_count = para_count + 1
  end
  select_paragraphs(para_count)
end

function M.shrink_selection()
  if has_ts_parser() then
    require('vim.treesitter._select').select_child(vim.v.count1)
    return
  end

  if para_count > 1 then
    para_count = para_count - 1
    select_paragraphs(para_count)
  else
    para_count = 0
    vim.cmd('normal! \27')
  end
end

--------------------------------------------------
----                 Chezmoi re-add current file  --
--------------------------------------------------
function M.chezmoi_re_add(file_path)
  -- Default to current buffer's file if no path is provided
  local target = file_path
  if not target or target == "" then
    target = vim.api.nvim_buf_get_name(0)
  end

  if not target or target == "" then
    vim.notify("chezmoi re-add: No file path provided or active buffer is empty", vim.log.levels.WARN)
    return
  end

  -- Run chezmoi re-add asynchronously in the background
  vim.system({ "chezmoi", "re-add", target }, { text = true }, function(result)
    vim.schedule(function()
      if result.code == 0 then
        vim.notify("chezmoi re-add: successfully updated " .. vim.fn.fnamemodify(target, ":t"), vim.log.levels.INFO)
      else
        vim.notify("chezmoi re-add failed: " .. (result.stderr or ""), vim.log.levels.WARN)
      end
    end)
  end)
end

--------------------------------------------------
-- Copy file path / selection reference for pasting into AI chats
--------------------------------------------------
function M.copy_ref(opts)
return function()
	local path = vim.fn.expand("%:.")
	local ref = path

	if opts.visual then
		local start_line = vim.fn.line("v")
		local end_line = vim.fn.line(".")
		if start_line > end_line then
			start_line, end_line = end_line, start_line
		end
		-- append the range, e.g. "lua/config/keymaps.lua:1:23"
		-- ref = path .. ":" .. start_line .. ":" .. end_line
		ref = "@" .. path .. ":" .. start_line .. "-" .. end_line
	end

	-- ask for an optional free-text note on the command line (Enter to skip)
	local note = vim.fn.input("Prompt (optional): ")
	if note ~= "" then
		ref = ref .. " " .. note
	end

	vim.fn.setreg("+", ref)
	vim.notify("Copied: " .. ref)
end
end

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

--------------------------------------------------
--  Open URL under cursor as markdown (reader)  --
--------------------------------------------------
function M.vertopen_url()
return function()
  local line = vim.api.nvim_get_current_line()
  local col = vim.api.nvim_win_get_cursor(0)[2] + 1 -- 1-indexed

  local url = nil

  -- AsciiDoc link syntax: https://example.com[link text]
  for start_pos, match_url, end_pos in line:gmatch("()(%S+%[[^%]]*%])()") do
    if col >= start_pos and col < end_pos then
      url = match_url:match("^(.-)%[")
      break
    end
  end

  -- fallback: bare URL under cursor
  if not url then
    for start_pos, match_url, end_pos in line:gmatch("()(https?://[^%s%[%]]+)()") do
      if col >= start_pos and col < end_pos then
        url = match_url
        break
      end
    end
  end

  if not url then
    vim.notify("No URL found under cursor", vim.log.levels.WARN)
    return
  end

  local tmpfile = vim.fn.tempname() .. ".md"
  local cmd = string.format(
    "reader -o %s > %s",
    vim.fn.shellescape(url),
    vim.fn.shellescape(tmpfile)
  )

  vim.notify("Fetching " .. url .. " ...", vim.log.levels.INFO)

  vim.fn.jobstart(cmd, {
    on_exit = function(_, exit_code)
      if exit_code ~= 0 then
        vim.notify("reader failed (exit code " .. exit_code .. ")", vim.log.levels.ERROR)
        return
      end
      vim.schedule(function()
        vim.cmd("tabnew " .. vim.fn.fnameescape(tmpfile))
        vim.bo.filetype = "markdown"
      end)
    end,
  })
end
end

-- local function vertopen_url()
--   local line = vim.api.nvim_get_current_line()
--   local col = vim.api.nvim_win_get_cursor(0)[2] + 1 -- 1-indexed
--
--   local url = nil
--
--   -- Look for AsciiDoc link syntax: https://example.com[link text]
--   for start_pos, match_url, end_pos in line:gmatch("()(%S+%[[^%]]*%])()") do
--     if col >= start_pos and col < end_pos then
--       -- strip the [text] part, keep only the URL
--       url = match_url:match("^(.-)%[")
--       break
--     end
--   end
--
--   -- fall back to a bare URL under the cursor if no AsciiDoc match found
--   if not url then
--     for start_pos, match_url, end_pos in line:gmatch("()(https?://[^%s%[%]]+)()") do
--       if col >= start_pos and col < end_pos then
--         url = match_url
--         break
--       end
--     end
--   end
--
--   if not url then
--     vim.notify("No URL found under cursor", vim.log.levels.WARN)
--     return
--   end
--
--   vim.cmd("tabnew")
--   vim.cmd("terminal reader " .. vim.fn.shellescape(url))
--   vim.cmd("startinsert")
-- end
-- vim.keymap.set("n", "gX", vertopen_url, { desc = "Open URL under cursor with reader (new tab)" 
--
--

--------------------------------------------------
--                 multicursor                  --
--------------------------------------------------
---I had issue with that, so I use a plugin
local mc_ns = vim.api.nvim_create_namespace('nvim.multicursor')

function M.has_multicursors()
  return #vim.api.nvim_buf_get_extmarks(0, mc_ns, 0, -1, {}) > 0
end

function M.word_start_motion()
  local col = vim.fn.col('.')
  local line = vim.fn.getline('.')
  local cur_char = line:sub(col, col)
  local prev_char = col > 1 and line:sub(col - 1, col - 1) or ''

  if cur_char:match('%s') then
    return 'w'
  end
  if prev_char:match('[%w_]') then
    return 'b'
  end
  return ''
end


return M


