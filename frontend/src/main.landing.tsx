import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import '@fontsource-variable/inter';
import './styles/index.css';
import { LandingSite } from './pages/landing/LandingSite';

const root = document.getElementById('root');
if (!root) throw new Error('Missing #root element');

createRoot(root).render(
  <StrictMode>
    <LandingSite demoUrl={import.meta.env.VITE_DEMO_URL} />
  </StrictMode>,
);
